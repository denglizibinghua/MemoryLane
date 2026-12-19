package com.memorylane.service;

import com.memorylane.config.DelegatingChatModel;
import com.memorylane.config.DelegatingEmbeddingModel;
import com.memorylane.config.DynamicChatModelFactory;
import com.memorylane.config.DynamicEmbeddingModelFactory;
import com.memorylane.entity.AiSettings;
import com.memorylane.repository.AiSettingsRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiSettingsServiceTest {

    @Test
    void dedicatedEmbeddingKeyIsSavedMaskedAndCanBeCleared() {
        AiSettings settings = baseSettings();
        AiSettingsRepository repository = mock(AiSettingsRepository.class);
        DynamicChatModelFactory chatFactory = mock(DynamicChatModelFactory.class);
        DynamicEmbeddingModelFactory embeddingFactory = mock(DynamicEmbeddingModelFactory.class);
        when(repository.findFirst()).thenReturn(Optional.of(settings));
        when(repository.save(any(AiSettings.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatFactory.create(any(AiSettings.class))).thenReturn(mock(ChatModel.class));
        when(embeddingFactory.create(any(AiSettings.class))).thenReturn(null);
        AiSettingsService service = new AiSettingsService(
                repository, chatFactory, embeddingFactory,
                new DelegatingChatModel(), new DelegatingEmbeddingModel());

        AiSettingsService.AiSettingsDTO setDto = new AiSettingsService.AiSettingsDTO();
        setDto.setEmbeddingApiKey("  sk-embed-dedicated-9876  ");
        Map<String, Object> saved = service.updateSettings(setDto);

        assertEquals("sk-embed-dedicated-9876", settings.getEmbeddingApiKey());
        assertEquals("sk-em...9876", saved.get("embeddingApiKey"));
        assertEquals("custom", saved.get("embeddingKeySource"));

        // A masked value echoed back must not overwrite the stored key.
        AiSettingsService.AiSettingsDTO maskedDto = new AiSettingsService.AiSettingsDTO();
        maskedDto.setEmbeddingApiKey("sk-em...9876");
        service.updateSettings(maskedDto);
        assertEquals("sk-embed-dedicated-9876", settings.getEmbeddingApiKey());

        AiSettingsService.AiSettingsDTO clearDto = new AiSettingsService.AiSettingsDTO();
        clearDto.setEmbeddingApiKey("");
        Map<String, Object> cleared = service.updateSettings(clearDto);

        assertNull(settings.getEmbeddingApiKey());
        assertNull(cleared.get("embeddingApiKey"));
        assertEquals("chat", cleared.get("embeddingKeySource"));
    }

    @Test
    void embeddingTestUsesDraftValuesWithoutSaving() {
        AiSettings settings = baseSettings();
        AiSettingsRepository repository = mock(AiSettingsRepository.class);
        DynamicChatModelFactory chatFactory = mock(DynamicChatModelFactory.class);
        DynamicEmbeddingModelFactory embeddingFactory = mock(DynamicEmbeddingModelFactory.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(repository.findFirst()).thenReturn(Optional.of(settings));
        when(embeddingFactory.create(any(AiSettings.class))).thenReturn(embeddingModel);
        when(embeddingModel.embed("连接测试")).thenReturn(new float[512]);
        AiSettingsService service = new AiSettingsService(
                repository, chatFactory, embeddingFactory,
                new DelegatingChatModel(), new DelegatingEmbeddingModel());

        AiSettingsService.AiSettingsDTO dto = new AiSettingsService.AiSettingsDTO();
        dto.setEmbeddingModel("bge-test");
        dto.setEmbeddingApiKey("draft-embed-key");
        Map<String, Object> result = service.testEmbeddingConnection(dto);

        assertEquals(true, result.get("success"));
        assertEquals(512, result.get("dimension"));
        assertEquals("openai:bge-test", result.get("modelKey"));
        ArgumentCaptor<AiSettings> captured = ArgumentCaptor.forClass(AiSettings.class);
        verify(embeddingFactory).create(captured.capture());
        assertEquals("draft-embed-key", captured.getValue().getEmbeddingApiKey());
        assertEquals("bge-test", captured.getValue().getEmbeddingModel());
        assertNull(settings.getEmbeddingApiKey());
        assertTrue(result.containsKey("latencyMs"));
    }

    @Test
    void embeddingTestReportsFailureMessage() {
        AiSettings settings = baseSettings();
        AiSettingsRepository repository = mock(AiSettingsRepository.class);
        DynamicChatModelFactory chatFactory = mock(DynamicChatModelFactory.class);
        DynamicEmbeddingModelFactory embeddingFactory = mock(DynamicEmbeddingModelFactory.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(repository.findFirst()).thenReturn(Optional.of(settings));
        when(embeddingFactory.create(any(AiSettings.class))).thenReturn(embeddingModel);
        when(embeddingModel.embed(anyString())).thenThrow(new RuntimeException("401 invalid key"));
        AiSettingsService service = new AiSettingsService(
                repository, chatFactory, embeddingFactory,
                new DelegatingChatModel(), new DelegatingEmbeddingModel());

        Map<String, Object> result = service.testEmbeddingConnection(new AiSettingsService.AiSettingsDTO());

        assertEquals(false, result.get("success"));
        assertEquals("401 invalid key", result.get("message"));
    }

    @Test
    void embeddingTestWithClearedDraftKeyFallsBackToChatKey() {
        AiSettings settings = baseSettings();
        settings.setEmbeddingApiKey("stored-dedicated-key");
        AiSettingsRepository repository = mock(AiSettingsRepository.class);
        DynamicChatModelFactory chatFactory = mock(DynamicChatModelFactory.class);
        DynamicEmbeddingModelFactory embeddingFactory = mock(DynamicEmbeddingModelFactory.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(repository.findFirst()).thenReturn(Optional.of(settings));
        when(embeddingFactory.create(any(AiSettings.class))).thenReturn(embeddingModel);
        when(embeddingModel.embed("连接测试")).thenReturn(new float[8]);
        AiSettingsService service = new AiSettingsService(
                repository, chatFactory, embeddingFactory,
                new DelegatingChatModel(), new DelegatingEmbeddingModel());

        AiSettingsService.AiSettingsDTO dto = new AiSettingsService.AiSettingsDTO();
        dto.setEmbeddingApiKey("");
        Map<String, Object> result = service.testEmbeddingConnection(dto);

        assertEquals(true, result.get("success"));
        ArgumentCaptor<AiSettings> captured = ArgumentCaptor.forClass(AiSettings.class);
        verify(embeddingFactory).create(captured.capture());
        assertNull(captured.getValue().getEmbeddingApiKey());
        assertEquals("sk-chat-1234567890", captured.getValue().getApiKey());
    }

    private AiSettings baseSettings() {
        AiSettings settings = new AiSettings();
        settings.setId(1L);
        settings.setProvider(DynamicChatModelFactory.PROVIDER_DEEPSEEK);
        settings.setApiKey("sk-chat-1234567890");
        settings.setModel("deepseek-chat");
        settings.setTemperature(0.3);
        settings.setEmbeddingEnabled(false);
        settings.setEmbeddingProvider("openai");
        settings.setEmbeddingModel("text-embedding-3-small");
        settings.setFactRerankEnabled(false);
        return settings;
    }
}
