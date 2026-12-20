package com.memorylane.dto;

import java.time.Instant;

/** Payload for manually correcting an active memory (eventTime=null clears it). */
public record UpdateMemoryRequest(
        String category,
        String content,
        Instant eventTime
) {}
