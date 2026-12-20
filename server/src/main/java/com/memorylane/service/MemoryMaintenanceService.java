package com.memorylane.service;

import com.memorylane.dto.CreateMemoryRequest;
import com.memorylane.dto.UpdateMemoryRequest;
import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.retrieval.SemanticSearch;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Locale;

/**
 * 记忆人工维护：手动新增、编辑纠错、软删除（移入历史版本，可恢复）。
 *
 * <p>内容被编辑时必须清掉旧向量再按新内容重算，避免语义检索继续用旧文本的向量；
 * 嵌入未启用或失败时保留空向量（不保留旧向量），之后可由设置页回填接口补齐。
 */
@Slf4j
@Service
public class MemoryMaintenanceService {

    public static final int MAX_CONTENT_LENGTH = 1000;

    private final MemoryRepository memoryRepository;
    private final ContactRepository contactRepository;
    private final SemanticSearch semanticSearch;
    private final TransactionTemplate transactionTemplate;

    public MemoryMaintenanceService(MemoryRepository memoryRepository,
                                    ContactRepository contactRepository,
                                    SemanticSearch semanticSearch,
                                    PlatformTransactionManager transactionManager) {
        this.memoryRepository = memoryRepository;
        this.contactRepository = contactRepository;
        this.semanticSearch = semanticSearch;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public record MemoryMutationResult(Memory memory, String embeddingStatus, String embeddingError) {}

    private record EmbeddingOutcome(String status, String error) {}

    public MemoryMutationResult create(CreateMemoryRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求内容不能为空");
        }
        if (request.contactId() == null) {
            throw new IllegalArgumentException("请选择联系人");
        }
        MemoryCategory category = parseCategory(request.category());
        String content = normalizeContent(request.content());
        Instant now = Instant.now();

        Memory memory = transactionTemplate.execute(status -> {
            Contact contact = contactRepository.findById(request.contactId())
                    .orElseThrow(() -> new IllegalArgumentException("联系人不存在"));
            Memory created = Memory.builder()
                    .contact(contact)
                    .category(category)
                    .content(content)
                    .confidence(1.0)
                    .sourceMsgIds(null)
                    .validFrom(now)
                    .eventTime(request.eventTime())
                    .needsReview(false)
                    .reviewReason(null)
                    .build();
            return memoryRepository.saveAndFlush(created);
        });
        if (memory == null) {
            throw new IllegalStateException("保存记忆失败");
        }
        EmbeddingOutcome embedding = generateEmbedding(memory);
        return new MemoryMutationResult(memory, embedding.status(), embedding.error());
    }

    public MemoryMutationResult update(Long memoryId, UpdateMemoryRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求内容不能为空");
        }
        MemoryCategory category = parseCategory(request.category());
        String content = normalizeContent(request.content());
        UpdateTxResult tx = transactionTemplate.execute(status -> {
            Memory memory = memoryRepository.findById(memoryId)
                    .orElseThrow(() -> new IllegalArgumentException("记忆不存在"));
            if (memory.getValidUntil() != null) {
                throw new IllegalArgumentException("历史版本不可直接编辑，请先恢复为有效记忆");
            }
            boolean contentChanged = !content.equals(memory.getContent());
            memory.setCategory(category);
            memory.setContent(content);
            memory.setEventTime(request.eventTime());
            memory.setNeedsReview(false);
            memory.setReviewReason(null);
            memory.setEditedAt(Instant.now());
            Memory saved = memoryRepository.saveAndFlush(memory);
            if (contentChanged) {
                // Content changed: old vector is stale even though model key/dimension still match.
                memoryRepository.clearEmbedding(saved.getId());
            }
            return new UpdateTxResult(saved, contentChanged);
        });
        if (tx == null) {
            throw new IllegalStateException("保存记忆失败");
        }
        if (!tx.contentChanged()) {
            return new MemoryMutationResult(tx.memory(), null, null);
        }
        EmbeddingOutcome embedding = generateEmbedding(tx.memory());
        return new MemoryMutationResult(tx.memory(), embedding.status(), embedding.error());
    }

    /** Soft delete: expire the memory so it moves to history and can be restored later. */
    public MemoryMutationResult delete(Long memoryId) {
        Memory memory = transactionTemplate.execute(status -> {
            Memory found = memoryRepository.findById(memoryId)
                    .orElseThrow(() -> new IllegalArgumentException("记忆不存在"));
            if (found.getValidUntil() != null) {
                throw new IllegalArgumentException("这条记忆已经在历史版本中");
            }
            found.setValidUntil(Instant.now());
            found.setSupersededBy(null);
            found.setNeedsReview(false);
            found.setReviewReason(null);
            return memoryRepository.save(found);
        });
        if (memory == null) {
            throw new IllegalStateException("删除记忆失败");
        }
        return new MemoryMutationResult(memory, null, null);
    }

    private record UpdateTxResult(Memory memory, boolean contentChanged) {}

    private EmbeddingOutcome generateEmbedding(Memory memory) {
        if (!semanticSearch.isEnabled()) {
            return new EmbeddingOutcome("SKIPPED_DISABLED", null);
        }
        try {
            SemanticSearch.WriteResult result = semanticSearch.generateAndStore(memory);
            if (result == null) {
                return new EmbeddingOutcome("FAILED", "向量更新未返回结果");
            }
            if (result.ok()) {
                return new EmbeddingOutcome(result.status().name(), null);
            }
            if (result.status() == SemanticSearch.WriteStatus.FAILED_DISABLED) {
                return new EmbeddingOutcome("SKIPPED_DISABLED", null);
            }
            if (result.status() == SemanticSearch.WriteStatus.SKIPPED_STALE) {
                log.info("Stale embedding result discarded for memory {}: {}",
                        memory.getId(), result.message());
                return new EmbeddingOutcome("SKIPPED_STALE", result.message());
            }
            log.warn("Embedding refresh failed for memory {}: {}", memory.getId(), result.message());
            return new EmbeddingOutcome(result.status().name(), result.message());
        } catch (Exception e) {
            String message = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage() : e.getClass().getSimpleName();
            log.warn("Embedding refresh failed for memory {}: {}", memory.getId(), message);
            return new EmbeddingOutcome("FAILED", message);
        }
    }

    private MemoryCategory parseCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("请选择记忆类别");
        }
        try {
            return MemoryCategory.valueOf(raw.trim().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("无效的记忆类别：" + raw);
        }
    }

    private String normalizeContent(String raw) {
        String content = raw == null ? "" : raw.trim();
        if (content.isEmpty()) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException("记忆内容不能超过 " + MAX_CONTENT_LENGTH + " 个字符");
        }
        return content;
    }
}
