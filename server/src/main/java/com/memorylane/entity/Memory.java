package com.memorylane.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

@Entity
@Table(name = "memories")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Memory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "contact_id", nullable = false)
    private Contact contact;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "memory_category")
    @ColumnTransformer(write = "?::memory_category")
    private MemoryCategory category;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(columnDefinition = "FLOAT DEFAULT 1.0")
    @Builder.Default
    private Double confidence = 1.0;

    @Column(name = "source_msg_ids", columnDefinition = "BIGINT[]")
    private Long[] sourceMsgIds;

    @Column(name = "valid_from")
    private Instant validFrom;

    @Column(name = "valid_until")
    private Instant validUntil;

    /** When the remembered event happened / is planned to happen (not when it was recorded). */
    @Column(name = "event_time")
    private Instant eventTime;

    /** Set on an expired (superseded) row: points at the memory that replaced it. */
    @Column(name = "superseded_by")
    private Long supersededBy;

    /** True when a possible conflict could not be resolved confidently and needs user review. */
    @Column(name = "needs_review", nullable = false)
    @Builder.Default
    private Boolean needsReview = false;

    @Column(name = "review_reason", length = 255)
    private String reviewReason;

    /** Last manual edit time (null when never edited by the user). */
    @Column(name = "edited_at")
    private Instant editedAt;

    // embedding: vector(1536) — handled via native queries for now
    // fts: tsvector — auto-maintained by DB trigger, read-only

    @Column(name = "reminder_scanned_at")
    private Instant reminderScannedAt;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    private Instant updatedAt;
}
