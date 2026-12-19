package com.memorylane.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.memorylane.retrieval.SearchResult;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 按需重排：用当前聊天模型从混合检索候选里挑出真正相关的记忆。
 *
 * <p>只在需求为「查事实」且设置里开启 factRerankEnabled 时由 {@link AdvisorService}
 * 调用。任何失败（超时、空响应、非 JSON、全部 ID 非法）都回退到原混合顺序，
 * 不让重排故障影响军师主流程。
 */
@Slf4j
@Service
public class MemoryRerankService {

    /** Keep in sync with experiments_m2.py: same prompt, top 10 for advisor evidence. */
    private static final String SYSTEM_PROMPT =
            "你是记忆相关性筛选器。根据问题从候选记忆中挑出真正能回答问题的记忆，"
                    + "按相关性从高到低排列（最多 10 条）。没有相关记忆就输出 []。"
                    + "只输出 JSON 整数数组，例如 [12, 3]，不要解释。";

    private final ChatClient chatClient;
    private final int timeoutMs;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "memorylane-rerank");
        t.setDaemon(true);
        return t;
    });

    public MemoryRerankService(ChatClient chatClient,
                               @Value("${memorylane.advisor.rerank-timeout-ms:8000}") int timeoutMs) {
        this.chatClient = chatClient;
        this.timeoutMs = timeoutMs;
    }

    public record RerankResult(
            List<SearchResult> results,
            boolean applied,
            String reason,
            int candidateCount,
            int keptCount,
            long latencyMs
    ) {}

    public RerankResult rerank(String question, List<SearchResult> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new RerankResult(List.of(), false, "没有候选记忆", 0, 0, 0);
        }
        long start = System.nanoTime();
        StringBuilder lines = new StringBuilder();
        for (SearchResult c : candidates) {
            String content = c.content() == null ? "" : c.content().replace('\n', ' ').replace('\r', ' ');
            if (content.length() > 250) content = content.substring(0, 250) + "…";
            lines.append("- 记忆#").append(c.id()).append("：").append(content).append('\n');
        }
        String userPrompt = "问题：" + question + "\n\n候选记忆：\n" + lines;

        Future<String> future = executor.submit(() -> chatClient.prompt()
                .system(SYSTEM_PROMPT)
                .user(userPrompt)
                .call()
                .content());
        try {
            String response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            List<Integer> ids = parseIds(response);
            if (ids == null) {
                return fallback(candidates, "重排响应无法解析", start);
            }
            if (ids.isEmpty()) {
                // A valid empty array from the model means "no relevant memory".
                return new RerankResult(List.of(), true, null,
                        candidates.size(), 0, elapsedMs(start));
            }
            Map<Long, SearchResult> byId = new LinkedHashMap<>();
            for (SearchResult c : candidates) byId.put(c.id(), c);
            List<SearchResult> ordered = new ArrayList<>();
            for (Integer id : ids) {
                SearchResult hit = byId.get(id.longValue());
                if (hit != null && !ordered.contains(hit)) ordered.add(hit);
                if (ordered.size() >= 10) break;
            }
            if (ordered.isEmpty()) {
                return fallback(candidates, "重排返回的 ID 不在候选中", start);
            }
            return new RerankResult(List.copyOf(ordered), true, null,
                    candidates.size(), ordered.size(), elapsedMs(start));
        } catch (TimeoutException e) {
            future.cancel(true);
            return fallback(candidates, "重排超时（>" + timeoutMs + "ms）", start);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("Memory rerank failed: {}", cause.toString());
            return fallback(candidates, "重排失败：" + cause.getClass().getSimpleName(), start);
        }
    }

    private RerankResult fallback(List<SearchResult> candidates, String reason, long start) {
        return new RerankResult(candidates, false, reason, candidates.size(),
                candidates.size(), elapsedMs(start));
    }

    /** Extract an integer JSON array; returns null when no array or invalid JSON. */
    static List<Integer> parseIds(String text) {
        if (text == null) return null;
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) return null;
        try {
            Object arr = new ObjectMapper().readValue(text.substring(start, end + 1), Object.class);
            if (!(arr instanceof List<?> list)) return null;
            List<Integer> out = new ArrayList<>();
            for (Object v : list) {
                int n;
                if (v instanceof Integer || v instanceof Long || v instanceof Short) {
                    long value = ((Number) v).longValue();
                    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) return null;
                    n = (int) value;
                } else if (v instanceof String str) {
                    try {
                        n = Integer.parseInt(str.trim());
                    } catch (NumberFormatException e) {
                        return null;
                    }
                } else {
                    // Nulls, decimals, arrays or objects mean the model did not follow schema.
                    return null;
                }
                if (!out.contains(n)) out.add(n);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
