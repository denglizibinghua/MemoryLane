package com.memorylane.controller;

import com.memorylane.entity.ExtractionTask;
import com.memorylane.service.ExtractionTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/import/extraction-tasks")
@RequiredArgsConstructor
public class ExtractionTaskController {

    private final ExtractionTaskService taskService;

    @GetMapping
    public ResponseEntity<List<ExtractionTask>> list(
            @RequestParam(required = false) Long contactId,
            @RequestParam(required = false, defaultValue = "false") boolean recent) {
        if (contactId != null) {
            return ResponseEntity.ok(taskService.listByContact(contactId));
        }
        return ResponseEntity.ok(taskService.listRecent());
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity<?> retry(
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "false") boolean force) {
        try {
            return ResponseEntity.ok(taskService.retry(id, force));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("message", e.getMessage()));
        }
    }
}
