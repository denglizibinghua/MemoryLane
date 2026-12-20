package com.memorylane.retrieval;

import com.memorylane.config.DelegatingEmbeddingModel;
import com.memorylane.entity.Memory;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * pgvector 语义搜索 + embedding 写入。
 *
 * <p>每条向量都记录来源模型（{@code embedding_model}）和维度（{@code embedding_dim}）。
 * 检索只比较当前已启用的模型空间里、维度一致的向量，绝不混用不同模型或维度的向量。
 * 嵌入调用有超时上限；失败、超时、空向量、维度不符都会返回可统计的失败原因。
 */
@Slf4j
@Component
public class SemanticSearch {

    public enum WriteStatus {
        WRITTEN, SKIPPED_EMPTY, SKIPPED_STALE, FAILED_DISABLED, FAILED_EMBED, FAILED_UPDATE
    }

    public record WriteResult(WriteStatus status, String message, String modelKey, Integer dimension) {
        public boolean ok() {
            return status == WriteStatus.WRITTEN;
        }
    }

    /** Result of one semantic query attempt; {@code used=false} means semantic retrieval did not run. */
    public record QueryResult(List<SearchResult> results, boolean used, String reason, Integer dimension) {}

    private record EmbedAttempt(float[] vector, String error) {}

    private final DelegatingEmbeddingModel embeddingModel;
    private final JdbcTemplate jdbc;
    private final long timeoutMs;
    private final ExecutorService embedExecutor;
    private volatile Integer lastDimension;
    private volatile String dimensionModelKey;
    private volatile String lastError;

    public SemanticSearch(DelegatingEmbeddingModel embeddingModel,
                          JdbcTemplate jdbc,
                          @Value("${memorylane.embedding.timeout-ms:15000}") long timeoutMs) {
        this.embeddingModel = embeddingModel;
        this.jdbc = jdbc;
        this.timeoutMs = timeoutMs;
        this.embedExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "memorylane-embed");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        embedExecutor.shutdownNow();
    }

    public boolean isEnabled() {
        return embeddingModel != null && embeddingModel.isEnabled();
    }

    public String currentModelKey() {
        return embeddingModel == null ? null : embeddingModel.getModelKey();
    }

    public Integer lastDimension() {
        return lastDimension;
    }

    public String lastError() {
        return lastError;
    }

    /**
     * 语义检索。仅使用当前模型空间、当前维度的有效记忆。
     * 使用余弦距离运算符建模序（可直接利用 pgvector 索引），分数仍为 {@code 1 - cosine_distance}。
     */
    public QueryResult query(String query, Long contactId, int limit) {
        if (!isEnabled()) {
            return new QueryResult(List.of(), false, "语义检索未启用（未配置 Embedding 服务）", lastDimension);
        }
        // Capture the embedding space before calling the model so a settings hot-swap
        // during the call cannot label/search a vector under a different model key.
        String modelKey = currentModelKey();
        if (modelKey == null || modelKey.isBlank()) {
            return new QueryResult(List.of(), false, "Embedding 模型标识缺失", lastDimension);
        }
        EmbedAttempt attempt = attemptEmbed(query);
        if (attempt.vector() == null) {
            return new QueryResult(List.of(), false, attempt.error(), lastDimension);
        }
        String vectorStr = toVectorLiteral(attempt.vector());
        if (vectorStr == null) {
            lastError = "Embedding 返回了非法向量（含 NaN/Infinity）";
            return new QueryResult(List.of(), false, lastError, lastDimension);
        }
        int dim = attempt.vector().length;
        lastDimension = dim;
        dimensionModelKey = modelKey;

        StringBuilder sql = new StringBuilder("""
                SELECT m.id, m.content, m.category::text, m.confidence,
                       m.contact_id, c.name AS contact_name,
                       1.0 - (m.embedding <=> ?::vector) AS score
                FROM memories m
                JOIN contacts c ON c.id = m.contact_id
                WHERE m.embedding IS NOT NULL
                  AND m.embedding_model = ?
                  AND m.embedding_dim = ?
                  AND m.valid_until IS NULL
                """);
        if (contactId != null) {
            sql.append(" AND m.contact_id = ?");
        }
        sql.append(" ORDER BY m.embedding <=> ?::vector LIMIT ?");

        try {
            List<SearchResult> results = jdbc.query(sql.toString(), ps -> {
                int i = 1;
                ps.setString(i++, vectorStr);
                ps.setString(i++, modelKey);
                ps.setInt(i++, dim);
                if (contactId != null) {
                    ps.setLong(i++, contactId);
                }
                ps.setString(i++, vectorStr);
                ps.setInt(i, limit);
            }, (rs, rowNum) -> new SearchResult(
                    "memory",
                    rs.getString("content"),
                    rs.getDouble("score"),
                    rs.getString("category"),
                    rs.getLong("id"),
                    rs.getLong("contact_id"),
                    rs.getString("contact_name"),
                    "semantic"
            ));
            lastError = null;
            return new QueryResult(results, true, null, dim);
        } catch (Exception e) {
            String msg = "向量检索失败：" + abbreviate(rootMessage(e), 200);
            lastError = msg;
            log.warn("Semantic search unavailable: {}", msg);
            return new QueryResult(List.of(), false, msg, dim);
        }
    }

    /** Backwards-compatible list-only semantic search. */
    public List<SearchResult> search(String query, Long contactId, int limit) {
        return query(query, contactId, limit).results();
    }

    /**
     * 为一条记忆生成并写入 embedding。返回实际写入结果，调用方据此统计成功/跳过/失败。
     */
    public WriteResult generateAndStore(Memory memory) {
        if (!isEnabled()) {
            return new WriteResult(WriteStatus.FAILED_DISABLED, "语义检索未启用", null, null);
        }
        if (memory == null || memory.getId() == null) {
            return new WriteResult(WriteStatus.FAILED_UPDATE, "记忆记录不存在", currentModelKey(), null);
        }
        String modelKey = currentModelKey();
        if (modelKey == null || modelKey.isBlank()) {
            return new WriteResult(WriteStatus.FAILED_EMBED, "Embedding 模型标识缺失", null, null);
        }
        // Snapshot the exact vector input before the slow model call. The write-back
        // must match this content snapshot and an active row, otherwise a slower edit
        // (or reindex) could overwrite a newer edit's vector.
        String contentSnapshot = memory.getContent();
        if (contentSnapshot == null || contentSnapshot.isBlank()) {
            return new WriteResult(WriteStatus.SKIPPED_EMPTY, "记忆内容为空", currentModelKey(), null);
        }
        EmbedAttempt attempt = attemptEmbed(contentSnapshot);
        if (attempt.vector() == null) {
            return new WriteResult(WriteStatus.FAILED_EMBED, attempt.error(), currentModelKey(), null);
        }
        String literal = toVectorLiteral(attempt.vector());
        if (literal == null) {
            return new WriteResult(WriteStatus.FAILED_EMBED, "Embedding 返回了非法向量（含 NaN/Infinity）",
                    currentModelKey(), attempt.vector().length);
        }
        int dim = attempt.vector().length;
        lastDimension = dim;
        dimensionModelKey = modelKey;
        try {
            int updated = jdbc.update(
                    """
                    UPDATE memories
                    SET embedding = ?::vector, embedding_model = ?, embedding_dim = ?
                    WHERE id = ? AND content = ? AND valid_until IS NULL
                    """,
                    literal, modelKey, dim, memory.getId(), contentSnapshot);
            if (updated == 1) {
                return new WriteResult(WriteStatus.WRITTEN, null, modelKey, dim);
            }
            String staleMessage = "记忆内容已变化或记录已失效，放弃过期向量";
            log.info("Embedding write skipped for memory {}: {}", memory.getId(), staleMessage);
            return new WriteResult(WriteStatus.SKIPPED_STALE, staleMessage, modelKey, dim);
        } catch (Exception e) {
            String msg = abbreviate(rootMessage(e), 200);
            log.warn("Embedding write failed for memory {}: {}", memory.getId(), msg);
            return new WriteResult(WriteStatus.FAILED_UPDATE, msg, modelKey, dim);
        }
    }

    /**
     * 当前模型的向量维度（未知时嵌入一次探测文本并缓存结果，不抛异常）。
     */
    public Integer resolveDimension() {
        if (!isEnabled()) return null;
        String key = currentModelKey();
        if (key == null || key.isBlank()) return null;
        Integer cached = lastDimension;
        if (cached != null && key.equals(dimensionModelKey)) return cached;
        EmbedAttempt attempt = attemptEmbed("dimension probe");
        if (attempt.vector() == null) return null;
        int dim = attempt.vector().length;
        lastDimension = dim;
        dimensionModelKey = key;
        return dim;
    }

    private EmbedAttempt attemptEmbed(String text) {
        if (!isEnabled()) {
            return new EmbedAttempt(null, "语义检索未启用（未配置 Embedding 服务）");
        }
        Future<float[]> future = null;
        try {
            future = embedExecutor.submit(() -> embeddingModel.embed(text));
            float[] vec = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (vec == null || vec.length == 0) {
                String msg = "Embedding 服务返回空向量";
                lastError = msg;
                return new EmbedAttempt(null, msg);
            }
            for (float v : vec) {
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    String msg = "Embedding 服务返回了非法向量（含 NaN/Infinity）";
                    lastError = msg;
                    return new EmbedAttempt(null, msg);
                }
            }
            lastError = null;
            return new EmbedAttempt(vec, null);
        } catch (TimeoutException e) {
            if (future != null) future.cancel(true);
            String msg = "Embedding 调用超时（>" + timeoutMs + "ms）";
            lastError = msg;
            log.warn(msg);
            return new EmbedAttempt(null, msg);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String msg = "Embedding 调用失败：" + abbreviate(rootMessage(cause), 160);
            lastError = msg;
            log.warn("Embedding failed: {}", msg);
            return new EmbedAttempt(null, msg);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            String msg = "Embedding 调用被中断";
            lastError = msg;
            return new EmbedAttempt(null, msg);
        } catch (Exception e) {
            String msg = "Embedding 调用异常：" + abbreviate(rootMessage(e), 160);
            lastError = msg;
            log.warn("Embedding failed: {}", msg);
            return new EmbedAttempt(null, msg);
        }
    }

    static String toVectorLiteral(float[] vec) {
        if (vec == null || vec.length == 0) return null;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vec.length; i++) {
            if (Float.isNaN(vec[i]) || Float.isInfinite(vec[i])) return null;
            if (i > 0) sb.append(',');
            sb.append(vec[i]);
        }
        sb.append("]");
        return sb.toString();
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null ? cur.getMessage() : cur.getClass().getSimpleName();
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
