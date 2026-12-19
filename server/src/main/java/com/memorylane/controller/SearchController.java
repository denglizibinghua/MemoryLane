package com.memorylane.controller;

import com.memorylane.retrieval.SearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 记忆搜索 API。
 */
@RestController
@RequestMapping("/api/v1/search")
@RequiredArgsConstructor
public class SearchController {

    private final SearchService searchService;

    /**
     * GET /api/v1/search?q=爬山&contactId=1&mode=hybrid
     *
     * @param q         搜索词
     * @param contactId 可选，限定联系人范围
     * @param mode      搜索模式：hybrid（默认）| keyword
     */
    @GetMapping
    public ResponseEntity<?> search(
            @RequestParam String q,
            @RequestParam(required = false) Long contactId,
            @RequestParam(defaultValue = "hybrid") String mode,
            @RequestParam(required = false) String context) {

        if (q == null || q.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "搜索词不能为空"));
        }
        return ResponseEntity.ok(searchService.search(q, contactId, mode));
    }
}
