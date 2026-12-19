package com.memorylane.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MemoryRerankServiceTest {

    @Test
    void parsesIntegerArrayAndDeduplicates() {
        assertEquals(List.of(12, 3, 7),
                MemoryRerankService.parseIds("说明文字\n[12, 3, 7]\n结束"));
        assertEquals(List.of(5, 2), MemoryRerankService.parseIds("[\"5\", 2, 5]"));
        assertEquals(List.of(), MemoryRerankService.parseIds("[]"));
    }

    @Test
    void invalidOrMissingArrayReturnsNull() {
        assertNull(MemoryRerankService.parseIds(null));
        assertNull(MemoryRerankService.parseIds("没有找到相关记忆"));
        assertNull(MemoryRerankService.parseIds("[12, oops"));
        assertNull(MemoryRerankService.parseIds("{\"ids\": 1}"));
        assertNull(MemoryRerankService.parseIds("[null]"));
        assertNull(MemoryRerankService.parseIds("[1.9]"));
        assertNull(MemoryRerankService.parseIds("[{\"id\":1}]"));
        assertNull(MemoryRerankService.parseIds("[1, \"bad\"]"));
    }
}
