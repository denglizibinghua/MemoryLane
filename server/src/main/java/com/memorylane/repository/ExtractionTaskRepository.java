package com.memorylane.repository;

import com.memorylane.entity.ExtractionTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExtractionTaskRepository extends JpaRepository<ExtractionTask, Long> {

    List<ExtractionTask> findByContactIdOrderByIdDesc(Long contactId);

    List<ExtractionTask> findTop20ByOrderByIdDesc();

    List<ExtractionTask> findByContactIdAndStatus(Long contactId, String status);
}
