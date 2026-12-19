package com.memorylane.service;

import com.memorylane.entity.ExtractionTask;
import com.memorylane.memory.MemoryExtractionService;
import com.memorylane.repository.ExtractionTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExtractionTaskServiceTest {

    @Test
    void enqueueCommitsTaskInNewTransactionBeforeStartingAsyncWorker() {
        ExtractionTaskRepository repository = mock(ExtractionTaskRepository.class);
        MemoryExtractionService extractionService = mock(MemoryExtractionService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(txManager.getTransaction(any())).thenReturn(status);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(10L))).thenReturn(5L);
        when(repository.save(any(ExtractionTask.class))).thenAnswer(inv -> {
            ExtractionTask task = inv.getArgument(0);
            task.setId(42L);
            return task;
        });

        ExtractionTaskService service = new ExtractionTaskService(
                repository, extractionService, jdbc, txManager);
        ExtractionTask task = service.enqueue(1L, List.of(10L));

        assertNotNull(task);
        assertEquals(42L, task.getId());
        assertEquals(1L, task.getContactId());
        assertEquals(5L, task.getConversationId());
        assertEquals("pending", task.getStatus());
        assertEquals(0, task.getAttempts());

        var order = inOrder(txManager, repository, extractionService);
        order.verify(txManager).getTransaction(any());
        order.verify(repository).save(any(ExtractionTask.class));
        order.verify(txManager).commit(status);
        order.verify(extractionService).runTaskAsync(42L);
    }
}
