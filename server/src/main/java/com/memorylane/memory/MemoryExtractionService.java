package com.memorylane.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.memorylane.entity.Contact;
import com.memorylane.entity.ExtractionTask;
import com.memorylane.entity.Memory;
import com.memorylane.entity.Message;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.ExtractionTaskRepository;
import com.memorylane.repository.MessageRepository;
import com.memorylane.retrieval.SemanticSearch;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 记忆提取编排服务 — 整个管线的主控。
 *
 * <p>每次导入会先创建一条 {@link ExtractionTask}，处理状态（pending/running/succeeded/failed）、
 * 尝试次数、最后错误与产出记忆数都会持久化；失败后可人工重试（有上限），
 * 已成功的任务重跑不会重复处理同一批消息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryExtractionService {

    private final ImportanceClassifier importanceClassifier;
    private final FactExtractor factExtractor;
    private final MemoryMerger memoryMerger;
    private final SemanticSearch semanticSearch;
    private final MessageRepository messageRepository;
    private final ContactRepository contactRepository;
    private final ExtractionTaskRepository taskRepository;
    private final ObjectMapper objectMapper;

    /**
     * 异步执行一条提取任务。幂等：已成功、正在运行或超过重试上限的任务会被直接跳过。
     */
    @Async
    public void runTaskAsync(Long taskId) {
        ExtractionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null) return;
        if ("succeeded".equals(task.getStatus()) || "running".equals(task.getStatus())) {
            return;
        }
        if (task.getAttempts() >= task.getMaxAttempts()) {
            task.setStatus("failed");
            task.setLastError("重试次数已达上限（" + task.getMaxAttempts() + "）");
            task.setFinishedAt(Instant.now());
            taskRepository.save(task);
            return;
        }
        Contact contact = contactRepository.findById(task.getContactId()).orElse(null);
        if (contact == null) {
            task.setStatus("failed");
            task.setLastError("联系人不存在");
            task.setFinishedAt(Instant.now());
            taskRepository.save(task);
            return;
        }

        task.setStatus("running");
        task.setAttempts(task.getAttempts() + 1);
        task.setLastError(null);
        taskRepository.save(task);
        log.info("Extraction task #{} started: contact={}, attempt={}, messages={}",
                task.getId(), contact.getName(), task.getAttempts(), task.getMessageIds().length);

        try {
            int created = runPipeline(contact, task);
            task.setStatus("succeeded");
            task.setMemoryCount(created);
        } catch (Exception e) {
            String msg = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage() : e.getClass().getSimpleName();
            if (msg.length() > 1000) msg = msg.substring(0, 1000);
            task.setStatus("failed");
            task.setLastError(msg);
            log.error("Extraction task #{} failed for contact={}", task.getId(), contact.getName(), e);
        } finally {
            task.setFinishedAt(Instant.now());
            taskRepository.save(task);
            log.info("Extraction task #{} finished: status={}, memories={}",
                    task.getId(), task.getStatus(), task.getMemoryCount());
        }
    }

    private int runPipeline(Contact contact, ExtractionTask task) {
        Long[] ids = task.getMessageIds();
        if (ids == null || ids.length == 0) return 0;

        // Skip messages that already belong to a different succeeded task (idempotent rerun)
        Set<Long> processed = new HashSet<>();
        for (ExtractionTask other : taskRepository.findByContactIdAndStatus(contact.getId(), "succeeded")) {
            if (other.getId().equals(task.getId())) continue;
            if (other.getMessageIds() != null) processed.addAll(List.of(other.getMessageIds()));
        }
        List<Long> pendingIds = new ArrayList<>();
        for (Long id : ids) {
            if (!processed.contains(id)) pendingIds.add(id);
        }
        if (pendingIds.isEmpty()) {
            log.info("Extraction task #{} skipped: all messages already processed by succeeded tasks", task.getId());
            return 0;
        }

        // ① 准备消息数据（ID + 内容），过滤无效消息
        List<Message> messages = messageRepository.findAllById(pendingIds);
        List<String> labeledMessages = new ArrayList<>();
        for (Message msg : messages) {
            String labeled = msg.getId() + ":" + msg.getSpeaker() + ":" + msg.getContent();
            if (MessageFilter.isValidLabeled(labeled)) {
                labeledMessages.add(labeled);
            }
        }
        if (labeledMessages.isEmpty()) {
            log.info("All messages filtered out for contact={} ({} total, 0 valid)",
                    contact.getName(), messages.size());
            return 0;
        }

        // ② 重要性分类
        String importanceJson = importanceClassifier.classify(labeledMessages);
        Map<Long, Integer> importanceMap = parseImportance(importanceJson);
        log.debug("Importance classified: {} important out of {}",
                importanceMap.size(), messages.size());

        // ③ 筛选 L2/L3 消息
        List<String> importantMessages = new ArrayList<>();
        List<Long> importantMsgIds = new ArrayList<>();
        for (Message msg : messages) {
            Integer importance = importanceMap.get(msg.getId());
            if (importance != null && importance >= 2) {
                importantMessages.add(msg.getSpeaker() + ":" + msg.getContent());
                importantMsgIds.add(msg.getId());
                msg.setImportance(importance);
            } else {
                msg.setImportance(1);
            }
        }
        messageRepository.saveAll(messages);

        if (importantMessages.isEmpty()) {
            log.info("No important messages found for contact={}", contact.getName());
            return 0;
        }

        // ④ 提取结构化事实（模型返回格式错误会在解析时抛异常，任务标为 failed）
        String factsJson = factExtractor.extract(importantMessages);
        List<ExtractedFact> facts = parseFacts(factsJson);
        log.info("Extracted {} facts from {} important messages", facts.size(), importantMessages.size());
        if (facts.isEmpty()) return 0;

        // ⑤ 合并入库 + 生成 embedding
        Instant now = Instant.now();
        Long[] msgIdArray = importantMsgIds.toArray(Long[]::new);
        List<Memory> created = memoryMerger.merge(facts, contact, msgIdArray, now);

        // ⑥ 为新记忆生成 embedding（失败不回滚记忆，只记录日志；之后可回填）
        for (Memory mem : created) {
            try {
                SemanticSearch.WriteResult wr = semanticSearch.generateAndStore(mem);
                if (wr.status() == SemanticSearch.WriteStatus.SKIPPED_STALE) {
                    log.info("Embedding skipped for changed/expired memory {}: {}", mem.getId(), wr.message());
                } else if (!wr.ok() && wr.status() != SemanticSearch.WriteStatus.FAILED_DISABLED) {
                    log.warn("Embedding failed for memory {}: {}", mem.getId(), wr.message());
                }
            } catch (Exception e) {
                log.warn("Embedding failed for memory {}: {}", mem.getId(), e.getMessage());
            }
        }
        return created.size();
    }

    private Map<Long, Integer> parseImportance(String json) {
        try {
            List<Map<String, Object>> list = objectMapper.readValue(
                    extractJsonArray(json), new TypeReference<>() {});
            Map<Long, Integer> result = new HashMap<>();
            for (Map<String, Object> item : list) {
                Long id = toLong(item.get("id"));
                Integer imp = toInt(item.get("importance"));
                if (id != null && imp != null && imp >= 1 && imp <= 3) {
                    result.put(id, imp);
                }
            }
            if (!list.isEmpty() && result.isEmpty()) {
                throw new IllegalStateException("重要性分类结果全部无效：" + abbreviate(json, 200));
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("重要性分类结果无法解析：" + abbreviate(json, 200), e);
        }
    }

    private List<ExtractedFact> parseFacts(String json) {
        try {
            List<Map<String, Object>> list = objectMapper.readValue(
                    extractJsonArray(json), new TypeReference<>() {});
            List<ExtractedFact> facts = new ArrayList<>();
            for (Map<String, Object> item : list) {
                String cat = (String) item.get("category");
                String content = (String) item.get("content");
                Double conf = toDouble(item.get("confidence"));
                if (cat != null && content != null && conf != null) {
                    try {
                        com.memorylane.entity.MemoryCategory category =
                                com.memorylane.entity.MemoryCategory.valueOf(cat.toLowerCase());
                        Object rawEventTime = item.get("eventTime") != null
                                ? item.get("eventTime") : item.get("event_time");
                        facts.add(new ExtractedFact(category, content,
                                Math.min(1.0, Math.max(0.0, conf)),
                                parseEventTime(rawEventTime)));
                    } catch (IllegalArgumentException e) {
                        log.debug("Unknown category: {}", cat);
                    }
                }
            }
            if (!list.isEmpty() && facts.isEmpty()) {
                throw new IllegalStateException("事实提取结果全部无效：" + abbreviate(json, 200));
            }
            return facts;
        } catch (Exception e) {
            throw new IllegalStateException("事实提取结果无法解析：" + abbreviate(json, 200), e);
        }
    }

    private String extractJsonArray(String response) {
        if (response == null || response.isBlank()) {
            throw new IllegalArgumentException("模型返回空响应");
        }
        String s = response.trim();
        int start = s.indexOf('[');
        int end = s.lastIndexOf(']');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("响应中缺少 JSON 数组");
        }
        return s.substring(start, end + 1);
    }

    /**
     * Accept ISO instant/offset/local datetime or date from the model.
     * Missing or unparseable values stay null (never guess an event time).
     */
    static Instant parseEventTime(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException ignored) {}
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDateTime.parse(s.replace(' ', 'T')).atZone(zone).toInstant();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDate.parse(s).atStartOfDay(zone).toInstant();
        } catch (DateTimeParseException ignored) {}
        return null;
    }

    private Long toLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            try { return Long.parseLong(s); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private Integer toInt(Object v) {
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s) {
            try { return Integer.parseInt(s); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private Double toDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        String oneLine = s.replaceAll("\\s+", " ");
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }
}
