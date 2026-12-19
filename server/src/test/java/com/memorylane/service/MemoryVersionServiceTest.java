package com.memorylane.service;

import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.MemoryRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MemoryVersionServiceTest {

    @Test
    void restoreExpiresTheReplacementAndRevivesOldMemory() {
        MemoryRepository repo = mock(MemoryRepository.class);
        Instant t2 = Instant.parse("2026-11-05T00:00:00Z");
        Memory old = Memory.builder().id(1L).category(MemoryCategory.personal_info)
                .content("在青岛工作").validUntil(t2).supersededBy(2L).build();
        Memory newer = Memory.builder().id(2L).category(MemoryCategory.personal_info)
                .content("已搬到上海").validFrom(t2).build();
        when(repo.findById(1L)).thenReturn(Optional.of(old));
        when(repo.findById(2L)).thenReturn(Optional.of(newer));
        when(repo.save(any(Memory.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = new MemoryVersionService(repo).restore(1L);

        assertNull(old.getValidUntil());
        assertNull(old.getSupersededBy());
        assertNotNull(newer.getValidUntil());
        assertEquals(Boolean.TRUE, newer.getNeedsReview());
        assertEquals(2L, result.get("expiredNewerId"));
    }
}
