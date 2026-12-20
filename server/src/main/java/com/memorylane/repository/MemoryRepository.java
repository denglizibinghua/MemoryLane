package com.memorylane.repository;

import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MemoryRepository extends JpaRepository<Memory, Long> {

    List<Memory> findByContactIdAndValidUntilIsNullOrderByConfidenceDesc(Long contactId);

    /** Native query to avoid PostgreSQL enum-vs-varchar type mismatch. */
    @Query(value = "SELECT * FROM memories WHERE contact_id = :contactId AND category::text = :category AND valid_until IS NULL",
           nativeQuery = true)
    List<Memory> findByContactIdAndCategoryAndValidUntilIsNull(@Param("contactId") Long contactId,
                                                                @Param("category") String category);

    List<Memory> findByContactIdAndValidUntilIsNull(Long contactId);

    List<Memory> findByContactIdAndValidUntilIsNotNullOrderByValidUntilDesc(Long contactId);

    List<Memory> findByContactId(Long contactId);

    void deleteByContactId(Long contactId);

    /** Clear vector provenance/content so an edited memory is never matched by its old embedding. */
    @Modifying
    @Query(value = "UPDATE memories SET embedding = NULL, embedding_model = NULL, embedding_dim = NULL WHERE id = :id",
           nativeQuery = true)
    int clearEmbedding(@Param("id") Long id);

    /** Find promise memories not yet scanned for reminders. */
    @Query(value = "SELECT * FROM memories WHERE category::text = 'promise' AND valid_until IS NULL AND reminder_scanned_at IS NULL",
           nativeQuery = true)
    List<Memory> findAllPromiseMemories();
}
