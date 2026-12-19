package com.memorylane.service;

import com.memorylane.entity.Memory;
import com.memorylane.entity.Message;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.repository.MessageRepository;
import com.memorylane.retrieval.SearchResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Turns ranked memory search results into citations with original message snippets.
 */
@Service
@RequiredArgsConstructor
public class MemoryEvidenceService {

    private final MemoryRepository memoryRepository;
    private final MessageRepository messageRepository;

    public record MessageCitation(Long id, Long conversationId, String speaker, String content, Instant rawTime) {}

    public record MemoryCitation(
            Long id,
            String category,
            String content,
            double confidence,
            double score,
            String matchedBy,
            List<MessageCitation> sources
    ) {}

    @Transactional(readOnly = true)
    public List<MemoryCitation> buildCitations(List<SearchResult> results) {
        if (results == null || results.isEmpty()) return List.of();
        List<Long> ids = results.stream().map(SearchResult::id).filter(Objects::nonNull).toList();
        Map<Long, Memory> byId = memoryRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Memory::getId, m -> m));

        Set<Long> messageIds = new HashSet<>();
        for (Memory m : byId.values()) {
            if (m.getSourceMsgIds() != null) {
                messageIds.addAll(Arrays.asList(m.getSourceMsgIds()));
            }
        }
        Map<Long, Message> messages = messageIds.isEmpty()
                ? Map.of()
                : messageRepository.findAllById(messageIds).stream()
                        .collect(Collectors.toMap(Message::getId, m -> m));

        List<MemoryCitation> citations = new ArrayList<>();
        for (SearchResult r : results) {
            Memory m = byId.get(r.id());
            if (m == null) continue;
            List<MessageCitation> sources = new ArrayList<>();
            if (m.getSourceMsgIds() != null) {
                for (Long mid : m.getSourceMsgIds()) {
                    Message msg = messages.get(mid);
                    if (msg == null) continue;
                    Long conversationId = msg.getConversation() != null ? msg.getConversation().getId() : null;
                    sources.add(new MessageCitation(
                            msg.getId(), conversationId, msg.getSpeaker(), msg.getContent(), msg.getRawTime()));
                }
                sources.sort(Comparator.comparing(MessageCitation::rawTime,
                        Comparator.nullsLast(Comparator.naturalOrder())));
            }
            citations.add(new MemoryCitation(
                    m.getId(),
                    m.getCategory() != null ? m.getCategory().name().toLowerCase() : "other",
                    m.getContent(),
                    m.getConfidence() != null ? m.getConfidence() : 0.0,
                    r.score(),
                    r.matchedBy(),
                    sources));
        }
        return citations;
    }
}
