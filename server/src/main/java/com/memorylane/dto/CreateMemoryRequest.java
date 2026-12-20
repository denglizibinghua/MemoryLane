package com.memorylane.dto;

import java.time.Instant;

/** Payload for manually adding a memory to a contact. */
public record CreateMemoryRequest(
        Long contactId,
        String category,
        String content,
        Instant eventTime
) {}
