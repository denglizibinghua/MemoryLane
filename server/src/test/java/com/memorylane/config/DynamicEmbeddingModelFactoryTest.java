package com.memorylane.config;

import com.memorylane.entity.AiSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DynamicEmbeddingModelFactoryTest {

    @Test
    void dedicatedEmbeddingKeyTakesPrecedence() {
        AiSettings settings = new AiSettings();
        settings.setApiKey("chat-key");
        settings.setEmbeddingApiKey("  embed-key  ");

        assertEquals("embed-key", DynamicEmbeddingModelFactory.resolveApiKey(settings));
    }

    @Test
    void blankEmbeddingKeyFallsBackToChatKey() {
        AiSettings settings = new AiSettings();
        settings.setApiKey("chat-key");

        assertEquals("chat-key", DynamicEmbeddingModelFactory.resolveApiKey(settings));

        settings.setEmbeddingApiKey("   ");
        assertEquals("chat-key", DynamicEmbeddingModelFactory.resolveApiKey(settings));
    }
}
