package com.memorylane.controller;

import com.memorylane.service.AdvisorService;
import com.memorylane.service.AdvisorService.SuggestResult;
import com.memorylane.service.AdvisorAskService;
import com.memorylane.service.AdvisorAskService.AskResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/advisor")
@RequiredArgsConstructor
public class AdvisorController {

    private final AdvisorService advisorService;
    private final AdvisorAskService advisorAskService;

    @PostMapping("/suggest")
    public ResponseEntity<?> suggest(@Valid @RequestBody SuggestRequest request) {
        try {
            return ResponseEntity.ok(advisorService.suggest(
                    request.contactId(), request.lastMessage(), request.recentContext(), request.need()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/ask")
    public ResponseEntity<?> ask(@Valid @RequestBody AskRequest request) {
        try {
            AskResult result = advisorAskService.ask(request.contactId(), request.question());
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    public record SuggestRequest(
            @NotNull Long contactId,
            @NotBlank String lastMessage,
            List<String> recentContext,
            String need
    ) {}

    public record AskRequest(
            @NotNull Long contactId,
            @NotBlank String question
    ) {}
}
