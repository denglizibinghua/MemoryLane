package com.memorylane.adapter;

import com.memorylane.config.DelegatingChatModel;
import com.memorylane.service.PromptTemplateService;
import com.memorylane.service.TesseractOcrService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ScreenshotAdapterTest {

    private DelegatingChatModel chatModel;
    private PromptTemplateService prompts;
    private TesseractOcrService tesseract;
    private MockMultipartFile image;

    @BeforeEach
    void setUp() {
        chatModel = mock(DelegatingChatModel.class);
        prompts = mock(PromptTemplateService.class);
        tesseract = mock(TesseractOcrService.class);
        when(prompts.getTemplate("ocr.screenshot.user")).thenReturn("ocr");
        try {
            BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            image = new MockMultipartFile("image", "shot.png", "image/png", bos.toByteArray());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void blankLlmResponseFallsBackToTesseractWithWarning() {
        when(chatModel.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("   ")))));
        when(tesseract.isAvailable()).thenReturn(true);
        when(tesseract.ocr(any(java.awt.image.BufferedImage.class))).thenReturn("张三: 周末有空吗");
        ScreenshotAdapter adapter = new ScreenshotAdapter(chatModel, prompts, tesseract, true);

        ScreenshotAdapter.OcrResult result = assertDoesNotThrow(() -> adapter.ocrDetailed(image));
        assertEquals("tesseract", result.engine());
        assertEquals("张三: 周末有空吗", result.text());
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void malformedButNonEmptyLlmTextIsReturnedForReview() {
        when(chatModel.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("今天天气不错\n没有格式")))));
        ScreenshotAdapter adapter = new ScreenshotAdapter(chatModel, prompts, tesseract, true);

        ScreenshotAdapter.OcrResult result = assertDoesNotThrow(() -> adapter.ocrDetailed(image));
        assertEquals("vision", result.engine());
        assertTrue(result.text().contains("没有格式"));
    }

    @Test
    void llmFailureWithoutLocalOcrExplainsBothReasons() {
        when(chatModel.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenThrow(new RuntimeException("timeout"));
        when(tesseract.isAvailable()).thenReturn(false);
        when(tesseract.getUnavailableReason()).thenReturn("缺少语言包 chi_sim.traineddata");
        ScreenshotAdapter adapter = new ScreenshotAdapter(chatModel, prompts, tesseract, true);

        Exception ex = assertThrows(Exception.class, () -> adapter.ocrDetailed(image));
        assertTrue(ex.getMessage().contains("timeout"));
        assertTrue(ex.getMessage().contains("缺少语言包"));
    }
}
