package com.memorylane.adapter;

import com.memorylane.config.DelegatingChatModel;
import com.memorylane.service.PromptTemplateService;
import com.memorylane.service.TesseractOcrService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.Media;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Screenshot input adapter — OCR chat records from screenshots via
 * multimodal LLM, falling back to Tesseract when the LLM fails or returns blank.
 *
 * <p>Non-empty but malformed LLM output is returned as-is with the engine name
 * "vision"; callers parse it and surface review warnings instead of silently importing.
 */
@Slf4j
@Component
public class ScreenshotAdapter {

    private final DelegatingChatModel chatModel;
    private final PromptTemplateService promptTemplateService;
    private final TesseractOcrService tesseractOcrService;
    private final boolean fallbackEnabled;

    public ScreenshotAdapter(DelegatingChatModel chatModel,
                             PromptTemplateService promptTemplateService,
                             TesseractOcrService tesseractOcrService,
                             @Value("${memorylane.ocr.fallback-enabled:true}") boolean fallbackEnabled) {
        this.chatModel = chatModel;
        this.promptTemplateService = promptTemplateService;
        this.tesseractOcrService = tesseractOcrService;
        this.fallbackEnabled = fallbackEnabled;
    }

    /** Outcome of one screenshot OCR attempt. */
    public record OcrResult(String text, String engine, List<String> warnings) {}

    /**
     * Run OCR on a chat screenshot via multimodal LLM, with optional Tesseract fallback.
     */
    public String ocr(MultipartFile image) throws Exception {
        return ocrDetailed(image).text();
    }

    /**
     * Run OCR with engine metadata and warnings.
     * Throws only when neither the multimodal model nor the local fallback produced text.
     */
    public OcrResult ocrDetailed(MultipartFile image) throws Exception {
        String llmFailure;
        try {
            String text = ocrViaLLM(image);
            return new OcrResult(text, "vision", new ArrayList<>());
        } catch (Exception e) {
            llmFailure = describe(e);
            log.warn("LLM OCR failed ({}), attempting fallback: enabled={}, tesseractAvailable={}",
                    llmFailure, fallbackEnabled, tesseractOcrService.isAvailable());
        }

        if (fallbackEnabled && tesseractOcrService.isAvailable()) {
            String tesseractResult = ocrViaTesseract(image);
            if (tesseractResult != null && !tesseractResult.isBlank()) {
                log.info("Tesseract fallback OK: {} chars", tesseractResult.length());
                List<String> warnings = new ArrayList<>();
                warnings.add("AI 识图失败（" + llmFailure + "），已切换离线 OCR。说话人、时间和文字可能有误，请校对后再导入。");
                return new OcrResult(tesseractResult.trim(), "tesseract", warnings);
            }
            throw new Exception("AI 识图失败（" + llmFailure + "），离线 OCR 也未能识别出文字");
        }

        String fallbackReason = !fallbackEnabled
                ? "离线 OCR 回退已禁用"
                : "离线 OCR 不可用：" + (tesseractOcrService.getUnavailableReason() != null
                        ? tesseractOcrService.getUnavailableReason() : "未安装");
        throw new Exception("AI 识图失败（" + llmFailure + "）；" + fallbackReason);
    }

    private String ocrViaLLM(MultipartFile image) throws Exception {
        log.info("LLM OCR: {} bytes, contentType={}", image.getSize(), image.getContentType());

        byte[] imageBytes = image.getBytes();
        String contentType = image.getContentType();
        if (contentType == null || contentType.isBlank()) {
            contentType = "image/png";
        }

        Media media = new Media(MimeTypeUtils.parseMimeType(contentType),
                new ByteArrayResource(imageBytes));
        String ocrPrompt = promptTemplateService.getTemplate("ocr.screenshot.user");
        UserMessage userMessage = new UserMessage(ocrPrompt, List.of(media));

        ChatResponse response = chatModel.call(new Prompt(List.of(userMessage)));
        if (response == null || response.getResult() == null
                || response.getResult().getOutput() == null) {
            throw new RuntimeException("多模态模型返回空响应");
        }
        String text = response.getResult().getOutput().getText();
        if (text == null || text.isBlank()) {
            throw new RuntimeException("多模态模型返回空白结果");
        }
        log.info("LLM OCR extracted {} chars", text.length());
        return text.strip();
    }

    private String ocrViaTesseract(MultipartFile image) {
        try {
            BufferedImage buf = ImageIO.read(image.getInputStream());
            if (buf == null) {
                log.warn("Tesseract: cannot decode image");
                return null;
            }
            return tesseractOcrService.ocr(buf);
        } catch (Exception e) {
            log.warn("Tesseract OCR error: {}", e.getMessage());
            return null;
        }
    }

    private static String describe(Throwable e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return msg.length() > 200 ? msg.substring(0, 200) + "…" : msg;
    }
}
