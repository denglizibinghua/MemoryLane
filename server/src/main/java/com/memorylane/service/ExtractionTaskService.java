package com.memorylane.service;

import com.memorylane.entity.ExtractionTask;
import com.memorylane.memory.MemoryExtractionService;
import com.memorylane.repository.ExtractionTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists extraction tasks and schedules/retries their asynchronous execution.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExtractionTaskService {

    private final ExtractionTaskRepository taskRepository;
    private final MemoryExtractionService extractionService;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;

    /**
     * Create a pending task, persist it (auto-commit via repository save) and start async processing.
     */
    public ExtractionTask enqueue(Long contactId, List<Long> messageIds) {
        if (contactId == null || messageIds == null || messageIds.isEmpty()) return null;
        // REQUIRES_NEW guarantees the task row is committed even when enqueue() is called
        // from an afterCommit callback (where the original transaction's resources are still bound).
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        ExtractionTask saved = tx.execute(status -> {
            Long conversationId = null;
            try {
                conversationId = jdbc.queryForObject(
                        "SELECT conversation_id FROM messages WHERE id = ?", Long.class, messageIds.get(0));
            } catch (Exception ignored) {
                // conversation lookup is informative only
            }
            ExtractionTask task = ExtractionTask.builder()
                    .contactId(contactId)
                    .conversationId(conversationId)
                    .messageIds(messageIds.toArray(Long[]::new))
                    .status("pending")
                    .attempts(0)
                    .maxAttempts(3)
                    .memoryCount(0)
                    .build();
            return taskRepository.save(task);
        });
        if (saved == null) return null;
        extractionService.runTaskAsync(saved.getId());
        return saved;
    }

    public List<ExtractionTask> listByContact(Long contactId) {
        return taskRepository.findByContactIdOrderByIdDesc(contactId);
    }

    public List<ExtractionTask> listRecent() {
        return taskRepository.findTop20ByOrderByIdDesc();
    }

    /**
     * Retry a failed task. Succeeded tasks are a no-op (never re-extract the same messages).
     * Exhausted attempts require {@code force=true} (explicit manual rerun).
     */
    public synchronized Map<String, Object> retry(Long taskId, boolean force) {
        ExtractionTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("提取任务不存在"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", task.getId());
        if ("succeeded".equals(task.getStatus())) {
            out.put("started", false);
            out.put("status", task.getStatus());
            out.put("message", "任务已完成，不会重复提取");
            return out;
        }
        if ("running".equals(task.getStatus()) || "pending".equals(task.getStatus())) {
            out.put("started", false);
            out.put("status", task.getStatus());
            out.put("message", "任务正在执行中");
            return out;
        }
        if (task.getAttempts() >= task.getMaxAttempts()) {
            if (!force) {
                throw new IllegalStateException("重试次数已达上限（" + task.getMaxAttempts()
                        + "），如需人工重跑请使用 force=true");
            }
            task.setAttempts(0);
        }
        task.setStatus("pending");
        task.setLastError(null);
        task.setFinishedAt(null);
        taskRepository.save(task);
        Long id = task.getId();
        extractionService.runTaskAsync(id);
        out.put("started", true);
        out.put("status", "pending");
        out.put("attempts", task.getAttempts());
        out.put("maxAttempts", task.getMaxAttempts());
        return out;
    }
}
