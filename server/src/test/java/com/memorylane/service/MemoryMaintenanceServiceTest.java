package com.memorylane.service;

import com.memorylane.dto.CreateMemoryRequest;
import com.memorylane.dto.UpdateMemoryRequest;
import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.retrieval.SemanticSearch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MemoryMaintenanceServiceTest {

    private MemoryRepository memoryRepository;
    private ContactRepository contactRepository;
    private SemanticSearch semanticSearch;
    private MemoryMaintenanceService service;

    @BeforeEach
    void setUp() {
        memoryRepository = mock(MemoryRepository.class);
        contactRepository = mock(ContactRepository.class);
        semanticSearch = mock(SemanticSearch.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new MemoryMaintenanceService(
                memoryRepository, contactRepository, semanticSearch, txManager);
        when(memoryRepository.saveAndFlush(any(Memory.class))).thenAnswer(inv -> {
            Memory m = inv.getArgument(0);
            if (m.getId() == null) m.setId(99L);
            return m;
        });
        when(memoryRepository.save(any(Memory.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createSavesManualMemoryAndReportsEmbeddingSuccess() {
        Contact contact = Contact.builder().id(7L).name("苏晚晴").build();
        when(contactRepository.findById(7L)).thenReturn(Optional.of(contact));
        when(semanticSearch.isEnabled()).thenReturn(true);
        when(semanticSearch.generateAndStore(any(Memory.class))).thenReturn(
                new SemanticSearch.WriteResult(SemanticSearch.WriteStatus.WRITTEN,
                        null, "openai:bge", 512));
        Instant eventTime = Instant.parse("2026-12-25T11:00:00Z");

        var result = service.create(new CreateMemoryRequest(
                7L, "preference", "  苏晚晴喜欢清汤锅。  ", eventTime));

        Memory saved = result.memory();
        assertEquals(99L, saved.getId());
        assertEquals(MemoryCategory.preference, saved.getCategory());
        assertEquals("苏晚晴喜欢清汤锅。", saved.getContent());
        assertEquals(1.0, saved.getConfidence());
        assertEquals(7L, saved.getContact().getId());
        assertNull(saved.getSourceMsgIds());
        assertEquals(eventTime, saved.getEventTime());
        assertNotNull(saved.getValidFrom());
        assertFalse(Boolean.TRUE.equals(saved.getNeedsReview()));
        assertEquals("WRITTEN", result.embeddingStatus());
        assertNull(result.embeddingError());
        verify(memoryRepository).saveAndFlush(saved);
        verify(semanticSearch).generateAndStore(saved);
    }

    @Test
    void createWhenEmbeddingDisabledSkipsVectorButSavesMemory() {
        Contact contact = Contact.builder().id(7L).name("苏晚晴").build();
        when(contactRepository.findById(7L)).thenReturn(Optional.of(contact));
        when(semanticSearch.isEnabled()).thenReturn(false);

        var result = service.create(new CreateMemoryRequest(
                7L, "promise", "下周三一起看展", null));

        assertEquals("SKIPPED_DISABLED", result.embeddingStatus());
        assertNull(result.embeddingError());
        verify(semanticSearch, never()).generateAndStore(any());
        verify(memoryRepository).saveAndFlush(any(Memory.class));
    }

    @Test
    void createValidatesCategoryContentAndContact() {
        Contact contact = Contact.builder().id(7L).name("苏晚晴").build();
        when(contactRepository.findById(7L)).thenReturn(Optional.of(contact));
        when(contactRepository.findById(404L)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreateMemoryRequest(null, "preference", "x", null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreateMemoryRequest(404L, "preference", "x", null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreateMemoryRequest(7L, "bogus", "x", null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreateMemoryRequest(7L, "preference", "   ", null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CreateMemoryRequest(7L, "preference", "长".repeat(1001), null)));
        verify(memoryRepository, never()).saveAndFlush(any());
    }

    @Test
    void updateContentClearsOldEmbeddingAndRegenerates() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("旧内容")
                .needsReview(true).reviewReason("可能冲突").build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));
        when(semanticSearch.isEnabled()).thenReturn(true);
        when(semanticSearch.generateAndStore(memory)).thenReturn(
                new SemanticSearch.WriteResult(SemanticSearch.WriteStatus.WRITTEN,
                        null, "openai:bge", 512));
        Instant eventTime = Instant.parse("2026-12-25T11:00:00Z");

        var result = service.update(5L, new UpdateMemoryRequest(
                "promise", "  新内容  ", eventTime));

        assertEquals("新内容", result.memory().getContent());
        assertEquals(MemoryCategory.promise, result.memory().getCategory());
        assertEquals(eventTime, result.memory().getEventTime());
        assertNotNull(result.memory().getEditedAt());
        assertFalse(Boolean.TRUE.equals(result.memory().getNeedsReview()));
        assertNull(result.memory().getReviewReason());
        assertEquals("WRITTEN", result.embeddingStatus());
        verify(memoryRepository).clearEmbedding(5L);
        verify(semanticSearch).generateAndStore(memory);
    }

    @Test
    void updateCategoryOrEventTimeOnlyKeepsExistingVector() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("内容不变").build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));

        var result = service.update(5L, new UpdateMemoryRequest(
                "personal_info", "内容不变", null));

        assertEquals(MemoryCategory.personal_info, result.memory().getCategory());
        assertNull(result.memory().getEventTime());
        assertNotNull(result.memory().getEditedAt());
        assertNull(result.embeddingStatus());
        assertNull(result.embeddingError());
        verify(memoryRepository, never()).clearEmbedding(any());
        verify(semanticSearch, never()).generateAndStore(any());
    }

    @Test
    void updateRejectsHistoryRows() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("旧内容")
                .validUntil(Instant.now()).build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.update(5L, new UpdateMemoryRequest("preference", "新内容", null)));
        assertTrue(error.getMessage().contains("历史版本"));
        verify(memoryRepository, never()).saveAndFlush(any());
        verify(memoryRepository, never()).clearEmbedding(any());
    }

    @Test
    void updateReportsEmbeddingFailureWithoutThrowing() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("旧内容").build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));
        when(semanticSearch.isEnabled()).thenReturn(true);
        when(semanticSearch.generateAndStore(memory)).thenReturn(
                new SemanticSearch.WriteResult(SemanticSearch.WriteStatus.FAILED_EMBED,
                        "连接超时", "openai:bge", null));

        var result = service.update(5L, new UpdateMemoryRequest("preference", "新内容", null));

        assertEquals("FAILED_EMBED", result.embeddingStatus());
        assertEquals("连接超时", result.embeddingError());
        verify(memoryRepository).clearEmbedding(5L);
    }

    @Test
    void deleteSoftExpiresMemoryForHistoryRestore() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("内容")
                .needsReview(true).reviewReason("待确认").build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));

        var result = service.delete(5L);

        assertNotNull(result.memory().getValidUntil());
        assertNull(result.memory().getSupersededBy());
        assertFalse(Boolean.TRUE.equals(result.memory().getNeedsReview()));
        assertNull(result.memory().getReviewReason());
        assertNull(result.embeddingStatus());
        verify(memoryRepository).save(memory);
    }

    @Test
    void deleteRejectsAlreadyExpiredMemory() {
        Memory memory = Memory.builder()
                .id(5L).category(MemoryCategory.preference).content("内容")
                .validUntil(Instant.now()).build();
        when(memoryRepository.findById(5L)).thenReturn(Optional.of(memory));

        assertThrows(IllegalArgumentException.class, () -> service.delete(5L));
        verify(memoryRepository, never()).save(any());
    }
}
