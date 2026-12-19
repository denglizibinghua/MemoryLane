package com.memorylane.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * One asynchronous memory-extraction attempt group for a batch of imported messages.
 *
 * <p>Status: {@code pending} → {@code running} → {@code succeeded} | {@code failed}.
 * A succeeded task is never re-run for its message ids (idempotent reruns); a failed task
 * can be retried via the API up to {@code maxAttempts}.
 */
@Entity
@Table(name = "extraction_tasks")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExtractionTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "contact_id", nullable = false)
    private Long contactId;

    @Column(name = "conversation_id")
    private Long conversationId;

    @Column(name = "message_ids", nullable = false, columnDefinition = "BIGINT[]")
    private Long[] messageIds;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "pending";

    @Column(nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    @Column(name = "max_attempts", nullable = false)
    @Builder.Default
    private Integer maxAttempts = 3;

    @Column(name = "memory_count", nullable = false)
    @Builder.Default
    private Integer memoryCount = 0;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;
}
