package com.memorylane.controller;

import com.memorylane.entity.Memory;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.retrieval.SemanticSearch;
import com.memorylane.service.AiSettingsService;
import com.memorylane.service.TesseractOcrService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI provider settings REST API.
 *
 * <p>Configure the active AI provider (OpenAI / DeepSeek / Ollama / Anthropic /
 * DashScope / ZhiPu / Moonshot / custom). Changes are persisted to the
 * {@code ai_settings} table and take effect immediately — no restart needed.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/settings")
public class AiSettingsController {

    private final AiSettingsService aiSettingsService;
    private final TesseractOcrService tesseractOcrService;
    private final SemanticSearch semanticSearch;
    private final MemoryRepository memoryRepository;
    private final JdbcTemplate jdbc;
    private final boolean ocrFallbackEnabled;

    public AiSettingsController(AiSettingsService aiSettingsService,
                                TesseractOcrService tesseractOcrService,
                                SemanticSearch semanticSearch,
                                MemoryRepository memoryRepository,
                                JdbcTemplate jdbc,
                                @Value("${memorylane.ocr.fallback-enabled:true}") boolean ocrFallbackEnabled) {
        this.aiSettingsService = aiSettingsService;
        this.tesseractOcrService = tesseractOcrService;
        this.semanticSearch = semanticSearch;
        this.memoryRepository = memoryRepository;
        this.jdbc = jdbc;
        this.ocrFallbackEnabled = ocrFallbackEnabled;
    }

    /** Current settings (API key masked) + supported providers. */
    @GetMapping("/ai")
    public Map<String, Object> getAiSettings() {
        return aiSettingsService.getSettings();
    }

    /** Update and hot-swap the active provider. */
    @PutMapping("/ai")
    public Map<String, Object> updateAiSettings(@RequestBody AiSettingsService.AiSettingsDTO dto) {
        return aiSettingsService.updateSettings(dto);
    }

    /** Verify a provider configuration with a test request. */
    @PostMapping("/ai/test")
    public Map<String, Object> testConnection(@RequestBody AiSettingsService.AiSettingsDTO dto) {
        return aiSettingsService.testConnection(dto);
    }

    /** Verify the embedding configuration (draft values allowed) without saving. */
    @PostMapping("/embedding/test")
    public Map<String, Object> testEmbeddingConnection(
            @RequestBody(required = false) AiSettingsService.AiSettingsDTO dto) {
        return aiSettingsService.testEmbeddingConnection(dto);
    }

    /** Report OCR fallback status (Tesseract availability, fallback enabled). */
    @GetMapping("/ocr-status")
    public Map<String, Object> ocrStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tesseractAvailable", tesseractOcrService.isAvailable());
        result.put("unavailableReason", tesseractOcrService.getUnavailableReason());
        result.put("fallbackEnabled", ocrFallbackEnabled);
        return result;
    }

    /**
     * Vector status for the current embedding space: extension version, column type,
     * model key + dimension, and coverage over currently valid memories.
     */
    @GetMapping("/embedding-status")
    public Map<String, Object> embeddingStatus() {
        boolean enabled = semanticSearch.isEnabled();
        String modelKey = semanticSearch.currentModelKey();
        Integer dim = enabled ? semanticSearch.resolveDimension() : semanticSearch.lastDimension();

        long totalValid = count("SELECT count(*) FROM memories WHERE valid_until IS NULL");
        long totalAll = count("SELECT count(*) FROM memories");
        long missing = count("SELECT count(*) FROM memories WHERE valid_until IS NULL AND embedding IS NULL");
        long withAny = count("SELECT count(*) FROM memories WHERE valid_until IS NULL AND embedding IS NOT NULL");
        long current = 0;
        if (enabled && modelKey != null && dim != null) {
            try {
                current = count("""
                        SELECT count(*) FROM memories
                        WHERE valid_until IS NULL AND embedding IS NOT NULL
                          AND embedding_model = ? AND embedding_dim = ?
                        """, modelKey, dim);
            } catch (Exception e) {
                log.warn("Embedding status query failed: {}", e.getMessage());
            }
        }
        long stale = Math.max(0, withAny - current);

        String extVersion = null;
        try {
            List<String> versions = jdbc.queryForList(
                    "SELECT extversion FROM pg_extension WHERE extname = 'vector'", String.class);
            extVersion = versions.isEmpty() ? null : versions.get(0);
        } catch (Exception ignored) {
            // extension catalog unavailable
        }
        String columnType = null;
        try {
            List<String> types = jdbc.queryForList("""
                    SELECT format_type(a.atttypid, a.atttypmod)
                    FROM pg_attribute a
                    WHERE a.attrelid = 'memories'::regclass AND a.attname = 'embedding' AND NOT a.attisdropped
                    """, String.class);
            columnType = types.isEmpty() ? null : types.get(0);
        } catch (Exception ignored) {
            // column missing
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("active", enabled);
        result.put("modelKey", modelKey);
        result.put("dimension", dim);
        result.put("lastError", semanticSearch.lastError());
        result.put("totalValidMemories", totalValid);
        result.put("totalMemories", totalAll);
        result.put("validWithCurrentVector", current);
        result.put("validWithStaleVector", stale);
        result.put("validMissingVector", missing);
        result.put("vectorExtensionVersion", extVersion);
        result.put("embeddingColumnType", columnType);
        result.put("vectorColumnPresent", columnType != null && columnType.startsWith("vector"));
        result.put("reason", enabled ? (semanticSearch.lastError() != null ? semanticSearch.lastError() : null)
                : "语义检索未启用（未配置 Embedding 服务）");
        return result;
    }

    /**
     * Reindex memories that do not yet have a vector from the current embedding model.
     *
     * <p>Keyset-paginated and idempotent: already-current rows are skipped (counted as skipped),
     * actual writes are counted as generated, failures are counted separately. A call can be
     * interrupted at any time and re-run; it resumes from missing rows.
     *
     * @param limit optional max rows to inspect in this call (omit/0 = all)
     */
    @PostMapping("/reindex-embeddings")
    public ResponseEntity<Map<String, Object>> reindexEmbeddings(
            @RequestParam(value = "limit", required = false) Integer limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (!semanticSearch.isEnabled()) {
            body.put("message", "语义检索未启用或未配置 Embedding 服务，无法回填向量");
            return ResponseEntity.badRequest().body(body);
        }
        long start = System.currentTimeMillis();
        String modelKey = semanticSearch.currentModelKey();
        Integer dim = semanticSearch.resolveDimension();
        int processed = 0;
        int generated = 0;
        int skipped = 0;
        int failed = 0;
        int attempted = 0;
        int consecutiveFailures = 0;
        boolean aborted = false;
        String abortReason = null;
        List<String> errors = new ArrayList<>();
        Long cursor = 0L;
        int pageSize = 100;
        int maxToProcess = (limit != null && limit > 0) ? limit : Integer.MAX_VALUE;

        outer:
        while (attempted < maxToProcess) {
            int fetch = Math.min(pageSize, Math.max(1, maxToProcess - attempted));
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT id, content, embedding_model, embedding_dim,
                           (embedding IS NOT NULL) AS has_vec
                    FROM memories
                    WHERE id > ? AND content IS NOT NULL AND btrim(content) <> ''
                      AND valid_until IS NULL
                    ORDER BY id
                    LIMIT ?
                    """, cursor, fetch);
            if (rows.isEmpty()) break;
            for (Map<String, Object> row : rows) {
                long id = ((Number) row.get("id")).longValue();
                cursor = id;
                processed++;
                String content = (String) row.get("content");
                String embModel = (String) row.get("embedding_model");
                Number embDim = (Number) row.get("embedding_dim");
                boolean hasVec = Boolean.TRUE.equals(row.get("has_vec"));
                if (hasVec && modelKey != null && modelKey.equals(embModel)
                        && dim != null && embDim != null && embDim.intValue() == dim) {
                    skipped++;
                    continue;
                }
                attempted++;
                Memory probe = Memory.builder().id(id).content(content).build();
                SemanticSearch.WriteResult wr = semanticSearch.generateAndStore(probe);
                switch (wr.status()) {
                    case WRITTEN -> {
                        generated++;
                        consecutiveFailures = 0;
                        if (dim == null && wr.dimension() != null) {
                            dim = wr.dimension();
                        }
                    }
                    case SKIPPED_EMPTY -> {
                        skipped++;
                        consecutiveFailures = 0;
                    }
                    case SKIPPED_STALE -> {
                        skipped++;
                        consecutiveFailures = 0;
                        log.info("Reindex skipped stale memory #{}: {}", id, wr.message());
                    }
                    default -> {
                        failed++;
                        consecutiveFailures++;
                        if (errors.size() < 5) {
                            errors.add("#" + id + ": " + wr.message());
                        }
                        if (consecutiveFailures >= 3) {
                            aborted = true;
                            abortReason = wr.message();
                            break outer;
                        }
                    }
                }
                if (attempted >= maxToProcess) break;
            }
        }

        long remaining = countPending(modelKey, dim);
        int totalEligible = (int) count("""
                SELECT count(*) FROM memories
                WHERE content IS NOT NULL AND btrim(content) <> '' AND valid_until IS NULL
                """);
        body.put("generated", generated);
        body.put("skipped", skipped);
        body.put("failed", failed);
        body.put("processed", processed);
        body.put("attempted", attempted);
        body.put("remaining", remaining);
        body.put("total", totalEligible);
        body.put("limit", limit);
        body.put("modelKey", modelKey);
        body.put("dimension", dim);
        body.put("elapsedMs", System.currentTimeMillis() - start);
        body.put("aborted", aborted);
        body.put("abortReason", abortReason);
        body.put("errors", errors);
        log.info("Reindex embeddings: generated={}, skipped={}, failed={}, remaining={}, aborted={}",
                generated, skipped, failed, remaining, aborted);
        return ResponseEntity.ok(body);
    }

    private long countPending(String modelKey, Integer dim) {
        try {
            if (modelKey == null || dim == null) {
                return count("""
                        SELECT count(*) FROM memories
                        WHERE content IS NOT NULL AND btrim(content) <> '' AND valid_until IS NULL
                          AND (embedding IS NULL OR embedding_model IS DISTINCT FROM ?)
                        """, modelKey);
            }
            return count("""
                    SELECT count(*) FROM memories
                    WHERE content IS NOT NULL AND btrim(content) <> '' AND valid_until IS NULL
                      AND (embedding IS NULL OR embedding_model IS DISTINCT FROM ? OR embedding_dim IS DISTINCT FROM ?)
                    """, modelKey, dim);
        } catch (Exception e) {
            return -1;
        }
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
