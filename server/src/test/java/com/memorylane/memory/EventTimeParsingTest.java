package com.memorylane.memory;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EventTimeParsingTest {

    @Test
    void parsesIsoOffsetAndLocalValues() {
        assertEquals(Instant.parse("2026-12-25T11:00:00Z"),
                MemoryExtractionService.parseEventTime("2026-12-25T19:00:00+08:00"));
        assertEquals(Instant.parse("2026-12-25T11:00:00Z"),
                MemoryExtractionService.parseEventTime("2026-12-25 19:00:00"));
        assertEquals(Instant.parse("2026-12-24T16:00:00Z"),
                MemoryExtractionService.parseEventTime("2026-12-25"));
    }

    @Test
    void missingOrInvalidValuesStayNull() {
        assertNull(MemoryExtractionService.parseEventTime(null));
        assertNull(MemoryExtractionService.parseEventTime("null"));
        assertNull(MemoryExtractionService.parseEventTime("下周三"));
        assertNull(MemoryExtractionService.parseEventTime(""));
    }
}
