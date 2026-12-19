package com.memorylane.controller;

import com.memorylane.adapter.ScreenshotAdapter;
import com.memorylane.adapter.TextPasteAdapter;
import com.memorylane.adapter.model.RawMessage;
import com.memorylane.dto.ImportTextRequest;
import com.memorylane.dto.ImportTextResponse;
import com.memorylane.dto.ImportTextResponse.ContactResult;
import com.memorylane.dto.SaveConversationRequest;
import com.memorylane.entity.Contact;
import com.memorylane.entity.Conversation;
import com.memorylane.entity.Message;
import com.memorylane.service.ExtractionTaskService;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.ConversationRepository;
import com.memorylane.repository.MessageRepository;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/import")
@RequiredArgsConstructor
public class ImportController {

    private final TextPasteAdapter textPasteAdapter;
    private final ScreenshotAdapter screenshotAdapter;
    private final ExtractionTaskService extractionTaskService;
    private final ContactRepository contactRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;

    /**
     * POST /api/v1/import/preview
     *
     * Parse text without persisting — returns detected platform and unique speakers
     * so the frontend can ask "who are you?" before the real import.
     */
    @PostMapping("/preview")
    public ResponseEntity<Map<String, Object>> preview(@Valid @RequestBody ImportTextRequest request) {
        List<RawMessage> parsed = textPasteAdapter.parse(
                request.content(),
                request.contactName(),
                request.platform()
        );

        // Determine platform from the first parsed message, fallback to request
        String platform = parsed.isEmpty() ? request.platform()
                : (parsed.get(0).platform() != null ? parsed.get(0).platform() : request.platform());

        Set<String> speakers = new LinkedHashSet<>();
        boolean hasSelf = false;
        for (RawMessage rm : parsed) {
            if ("self".equals(rm.speaker()) || "我".equals(rm.speaker())) {
                hasSelf = true;
                continue;
            }
            if (rm.speaker() != null && !rm.speaker().isBlank() && !"self".equals(rm.speaker())) {
                speakers.add(rm.speaker().trim());
            }
        }

        return ResponseEntity.ok(Map.of(
                "platform", platform,
                "speakers", speakers,
                "messageCount", parsed.size(),
                "hasSelf", hasSelf
        ));
    }

    /**
     * POST /api/v1/import/text
     *
     * Full import: parse → distribute to contacts → persist.
     * Memory extraction is triggered per contact after the transaction commits.
     */
    @PostMapping("/text")
    public ResponseEntity<ImportTextResponse> importText(@Valid @RequestBody ImportTextRequest request) {
        log.info("Received text import: {} chars, platform={}, selfName={}",
                request.content().length(), request.platform(), request.selfName());

        ImportTextResponse response = textPasteAdapter.process(request);

        // Trigger memory extraction for each affected contact
        if (response.contacts() != null) {
            for (ContactResult cr : response.contacts()) {
                if (cr.messageIds() != null && !cr.messageIds().isEmpty()) {
                    Contact contact = contactRepository.findById(cr.contactId()).orElse(null);
                    if (contact != null) {
                        log.info("Triggering memory extraction for contact '{}' ({} messages)",
                                contact.getName(), cr.messageIds().size());
                        extractionTaskService.enqueue(contact.getId(), cr.messageIds());
                    }
                }
            }
        }

        return ResponseEntity.accepted().body(response);
    }

    /**
     * POST /api/v1/import/screenshot/preview
     *
     * OCR-only preview — returns extracted text + detected info so the user
     * can review and correct before the real import.
     */
    @PostMapping(value = "/screenshot/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> previewScreenshot(
            @RequestPart("image") MultipartFile image) {

        if (image.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "截图文件为空"));
        }

        try {
            com.memorylane.adapter.ScreenshotAdapter.OcrResult ocr = screenshotAdapter.ocrDetailed(image);
            String ocrText = ocr.text();

            // Run preview parsing to detect platform and speakers
            List<RawMessage> parsed = textPasteAdapter.parse(ocrText, null, "auto");
            String platform = parsed.isEmpty() ? "auto"
                    : (parsed.get(0).platform() != null ? parsed.get(0).platform() : "auto");

            Set<String> speakers = new LinkedHashSet<>();
            boolean hasSelf = false;
            for (RawMessage rm : parsed) {
                if ("self".equals(rm.speaker()) || "我".equals(rm.speaker())) {
                    hasSelf = true;
                    continue;
                }
                if (rm.speaker() != null && !rm.speaker().isBlank() && !"self".equals(rm.speaker())) {
                    speakers.add(rm.speaker().trim());
                }
            }

            long lineCount = ocrText.lines().map(String::trim).filter(l -> !l.isEmpty()).count();
            List<String> warnings = new ArrayList<>(ocr.warnings());
            if (parsed.isEmpty()) {
                warnings.add("没有解析出聊天消息，请检查文字是否为「说话人: 内容」格式，并手动校对后再导入。");
            } else if (lineCount > 0 && parsed.size() < lineCount * 0.6) {
                warnings.add("部分行未识别为标准消息（识别 " + parsed.size() + " 条 / " + lineCount
                        + " 行），请校对后再导入。");
            }
            if (ocrText.length() < 8) {
                warnings.add("识别出的文字过少，请确认截图清晰完整。");
            }

            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("ocrText", ocrText);
            body.put("platform", platform);
            body.put("speakers", speakers);
            body.put("messageCount", parsed.size());
            body.put("hasSelf", hasSelf);
            body.put("engine", ocr.engine());
            body.put("lineCount", lineCount);
            body.put("parsedCount", parsed.size());
            body.put("needsReview", !warnings.isEmpty());
            body.put("warnings", warnings);
            return ResponseEntity.ok(body);
        } catch (Exception e) {
            log.error("Screenshot preview failed", e);
            return ResponseEntity.internalServerError()
                    .body(Map.of("message", "截图识别失败: " + e.getMessage()));
        }
    }

    /**
     * POST /api/v1/import/screenshot
     *
     * Upload a chat screenshot image → OCR via multimodal LLM → parse → persist.
     * Reuses TextPasteAdapter for the full import pipeline.
     */
    @PostMapping(value = "/screenshot", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> importScreenshot(
            @RequestPart("image") MultipartFile image,
            @RequestParam(value = "contactName", required = false) String contactName,
            @RequestParam(value = "selfName", required = false) String selfName,
            @RequestParam(value = "platform", defaultValue = "auto") String platform) {

        if (image.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "截图文件为空"));
        }

        log.info("Screenshot import: {} bytes, platform={}, selfName={}",
                image.getSize(), platform, selfName);

        try {
            // Step 1: OCR → raw text
            String ocrText = screenshotAdapter.ocr(image);
            log.info("OCR extracted {} chars", ocrText.length());

            // Step 2: Reuse the existing text import pipeline
            ImportTextResponse response = textPasteAdapter.process(
                    new ImportTextRequest(selfName, contactName, platform, ocrText));

            // Step 3: Trigger memory extraction (mirrors importText endpoint)
            if (response.contacts() != null) {
                for (ContactResult cr : response.contacts()) {
                    if (cr.messageIds() != null && !cr.messageIds().isEmpty()) {
                        Contact contact = contactRepository.findById(cr.contactId()).orElse(null);
                        if (contact != null) {
                            log.info("Triggering memory extraction for contact '{}' ({} messages)",
                                    contact.getName(), cr.messageIds().size());
                            extractionTaskService.enqueue(contact.getId(), cr.messageIds());
                        }
                    }
                }
            }

            return ResponseEntity.accepted().body(response);
        } catch (Exception e) {
            log.error("Screenshot import failed", e);
            return ResponseEntity.internalServerError()
                    .body(Map.of("message", "截图识别失败: " + e.getMessage()));
        }
    }

    /**
     * POST /api/v1/import/conversation
     *
     * Saves a simulated conversation from the Advisor chat simulator.
     * Messages are already structured speaker:content pairs — no parsing needed.
     * Wrapped in a transaction for atomicity; memory extraction fires after commit.
     */
    @PostMapping("/conversation")
    @Transactional
    public ResponseEntity<?> saveConversation(
            @Valid @RequestBody SaveConversationRequest request) {
        Contact contact = contactRepository.findById(request.contactId()).orElse(null);
        if (contact == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "联系人不存在"));
        }

        String taskId = UUID.randomUUID().toString();
        log.info("[import:{}] Conversation save: contactId={}, {} messages",
                taskId, request.contactId(), request.messages().size());

        Conversation conv = conversationRepository
                .findByContactIdAndPlatform(contact.getId(), "simulated")
                .orElseGet(() -> conversationRepository.save(
                        Conversation.builder().contact(contact).platform("simulated").build()));

        int newCount = 0;
        int dupCount = 0;
        List<Long> msgIds = new ArrayList<>();
        Instant firstTime = null;
        Instant lastTime = null;
        Instant now = Instant.now();

        for (SaveConversationRequest.ConversationMessage cm : request.messages()) {
            String hash = sha256(cm.speaker() + "|" + cm.content());
            if (messageRepository.existsByConversationIdAndContentHash(conv.getId(), hash)) {
                dupCount++;
                continue;
            }

            Instant msgTime = cm.rawTime() != null ? cm.rawTime() : now;
            Message msg = Message.builder()
                    .conversation(conv)
                    .speaker(cm.speaker())
                    .content(cm.content())
                    .rawTime(msgTime)
                    .contentHash(hash)
                    .build();
            msg = messageRepository.save(msg);
            msgIds.add(msg.getId());
            newCount++;

            if (firstTime == null || msgTime.isBefore(firstTime)) firstTime = msgTime;
            if (lastTime == null || msgTime.isAfter(lastTime)) lastTime = msgTime;
        }

        conv.setMessageCount(conv.getMessageCount() + newCount);
        if (firstTime != null && (conv.getFirstMsgAt() == null || firstTime.isBefore(conv.getFirstMsgAt()))) {
            conv.setFirstMsgAt(firstTime);
        }
        if (lastTime != null && (conv.getLastMsgAt() == null || lastTime.isAfter(conv.getLastMsgAt()))) {
            conv.setLastMsgAt(lastTime);
        }
        conversationRepository.save(conv);

        log.info("[import:{}] Conversation saved: {} new, {} dup", taskId, newCount, dupCount);

        ImportTextResponse response = new ImportTextResponse(taskId,
                new ImportTextResponse.ImportStats(newCount, dupCount, 0),
                List.of(new ContactResult(contact.getId(), contact.getName(), newCount, msgIds)));

        // Trigger memory extraction only after the transaction commits,
        // so the async thread sees all persisted messages.
        if (!msgIds.isEmpty()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    extractionTaskService.enqueue(contact.getId(), msgIds);
                }
            });
        }

        return ResponseEntity.accepted().body(response);
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes());
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }
}
