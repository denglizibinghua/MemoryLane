package com.memorylane.retrieval;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 统一检索服务 — 编排全文搜索和语义搜索：
 * <ul>
 *   <li>keyword：仅 PostgreSQL 全文检索</li>
 *   <li>semantic：仅向量检索（实验 / 调试用）</li>
 *   <li>hybrid：FTS + 语义，RRF 融合后保留融合名次</li>
 * </ul>
 * 语义服务未启用、嵌入失败或超时时，hybrid 自动回退为全文检索，并在响应里说明原因。
 */
@Service
@RequiredArgsConstructor
public class SearchService {

    private final FullTextSearch fullTextSearch;
    private final SemanticSearch semanticSearch;

    private static final int TOP_N = 20;

    public record SemanticMeta(boolean active, String modelKey, Integer dimension, String reason) {}

    public record SearchResponse(
            String query,
            String requestedMode,
            String effectiveMode,   // "hybrid" | "keyword" | "semantic" | "unavailable"
            SemanticMeta semantic,
            long latencyMs,
            List<SearchResult> results
    ) {}

    /**
     * 混合搜索 — FTS + 语义 + RRF 融合（结果顺序即最终名次，调用方不要再按原始分数重排）。
     */
    public List<SearchResult> hybridSearch(String query, Long contactId) {
        return search(query, contactId, "hybrid").results();
    }

    /**
     * 仅关键词搜索。
     */
    public List<SearchResult> keywordSearch(String query, Long contactId) {
        return fullTextSearch.search(query, contactId, TOP_N);
    }

    public SearchResponse search(String query, Long contactId, String mode) {
        long start = System.nanoTime();
        String requested = normalizeMode(mode);

        if ("keyword".equals(requested)) {
            List<SearchResult> results = fullTextSearch.search(query, contactId, TOP_N);
            SemanticMeta meta = new SemanticMeta(
                    semanticSearch.isEnabled(),
                    semanticSearch.currentModelKey(),
                    semanticSearch.lastDimension(),
                    semanticSearch.isEnabled() ? "仅关键词模式，未调用语义检索" : "语义检索未启用");
            return new SearchResponse(query, requested, "keyword", meta, elapsedMs(start), results);
        }

        SemanticSearch.QueryResult sem = semanticSearch.query(query, contactId, TOP_N);
        SemanticMeta meta = new SemanticMeta(
                sem.used(), semanticSearch.currentModelKey(), sem.dimension(), sem.reason());

        if ("semantic".equals(requested)) {
            return new SearchResponse(query, requested, sem.used() ? "semantic" : "unavailable",
                    meta, elapsedMs(start), sem.results());
        }

        if (!sem.used()) {
            List<SearchResult> results = fullTextSearch.search(query, contactId, TOP_N);
            return new SearchResponse(query, "hybrid", "keyword", meta, elapsedMs(start), results);
        }

        List<SearchResult> fts = fullTextSearch.search(query, contactId, TOP_N);
        List<SearchResult> fused = HybridRanker
                .fuse(fts, sem.results(), SearchResult::id, TOP_N)
                .stream()
                .map(r -> {
                    SearchResult base = r.item();
                    String matchedBy = String.join("+", r.sources());
                    return new SearchResult(
                            base.type(), base.content(), r.score(), base.category(),
                            base.id(), base.contactId(), base.contactName(), matchedBy);
                })
                .toList();
        return new SearchResponse(query, "hybrid", "hybrid", meta, elapsedMs(start), fused);
    }

    private static String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) return "hybrid";
        return switch (mode.trim().toLowerCase()) {
            case "keyword", "fulltext" -> "keyword";
            case "semantic", "vector" -> "semantic";
            default -> "hybrid";
        };
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }
}
