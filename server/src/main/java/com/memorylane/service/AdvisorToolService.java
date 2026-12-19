package com.memorylane.service;

import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.Reminder;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.repository.ReminderRepository;
import com.memorylane.retrieval.SearchResult;
import com.memorylane.retrieval.SearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 军师资料查询工具：只读查询联系人资料、记忆、约定/提醒，以及生成待确认提醒提案。
 *
 * <p>所有工具都绑定单个联系人（由调用方创建 session），避免跨联系人串数据。
 * 提醒工具只往 session 的提案列表里写，绝不直接写 reminders 表；
 * 必须由用户在界面上点击「确认创建」后走现有手动创建接口。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdvisorToolService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DISPLAY_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(SHANGHAI);
    private static final int MAX_TOOL_RESULT_CHARS = 240;

    private final SearchService searchService;
    private final MemoryRepository memoryRepository;
    private final ReminderRepository reminderRepository;

    public ContactToolSession createSession(Contact contact) {
        return new ContactToolSession(contact, searchService, memoryRepository, reminderRepository);
    }

    public record ToolCall(String tool, String args, String resultSummary) {}

    public record ReminderProposal(
            Long contactId,
            String title,
            Instant eventTime,
            Instant remindAt,
            String sourceText
    ) {}

    public static final class ContactToolSession {

        private final Contact contact;
        private final SearchService searchService;
        private final MemoryRepository memoryRepository;
        private final ReminderRepository reminderRepository;
        private final List<ToolCall> calls = new ArrayList<>();
        private final List<ReminderProposal> proposals = new ArrayList<>();

        private ContactToolSession(Contact contact,
                                   SearchService searchService,
                                   MemoryRepository memoryRepository,
                                   ReminderRepository reminderRepository) {
            this.contact = contact;
            this.searchService = searchService;
            this.memoryRepository = memoryRepository;
            this.reminderRepository = reminderRepository;
        }

        public List<ToolCall> calls() {
            return List.copyOf(calls);
        }

        public List<ReminderProposal> proposals() {
            return List.copyOf(proposals);
        }

        private void record(String tool, String args, String result) {
            calls.add(new ToolCall(tool, args, truncate(result, MAX_TOOL_RESULT_CHARS)));
        }

        @Tool(name = "search_contact_memories",
                description = "用自然语言查询该联系人的有效历史记忆（混合检索，最多返回 5 条）。"
                        + "返回带 记忆#id、类别、内容、事件时间和记录时间的列表；没有命中时说没有找到。")
        public String searchContactMemories(
                @ToolParam(description = "要查询的主题或问题关键词，例如 忌口、工作、约定") String query) {
            String q = query == null ? "" : query.trim();
            if (q.isEmpty()) {
                record("search_contact_memories", "（空）", "请提供查询关键词");
                return "请提供查询关键词。";
            }
            try {
                SearchService.SearchResponse response = searchService.search(q, contact.getId(), "hybrid");
                List<SearchResult> results = response.results().stream().limit(5).toList();
                if (results.isEmpty()) {
                    record("search_contact_memories", q, "没有找到相关有效记忆");
                    return "没有找到与「" + q + "」相关的有效记忆。";
                }
                StringBuilder sb = new StringBuilder("查询到 " + results.size() + " 条有效记忆：\n");
                for (SearchResult r : results) {
                    Memory memory = memoryRepository.findById(r.id()).orElse(null);
                    sb.append("- 记忆#").append(r.id())
                            .append(" [").append(r.category()).append("] ")
                            .append(r.content());
                    if (memory != null && memory.getEventTime() != null) {
                        sb.append("（事件时间 ").append(DISPLAY_TIME.format(memory.getEventTime())).append("）");
                    }
                    sb.append('\n');
                }
                record("search_contact_memories", q, "命中 " + results.size() + " 条");
                return sb.toString().trim();
            } catch (Exception e) {
                log.warn("Tool search_contact_memories failed: {}", e.getMessage());
                record("search_contact_memories", q, "查询失败");
                return "记忆检索失败，请直接说明无法查询，不要编造。";
            }
        }

        @Tool(name = "list_contact_agreements",
                description = "查询该联系人的有效约定记忆（promise）和已保存的提醒列表，"
                        + "包含内容、事件时间、提醒时间和确认状态。")
        public String listContactAgreements() {
            List<Memory> promises = memoryRepository
                    .findByContactIdAndCategoryAndValidUntilIsNull(contact.getId(), "promise");
            List<Reminder> reminders = reminderRepository.findByContactIdOrderByRemindAtDesc(contact.getId());
            StringBuilder sb = new StringBuilder();
            if (promises.isEmpty() && reminders.isEmpty()) {
                record("list_contact_agreements", "全部", "没有约定或提醒");
                return "没有查到与「" + contact.getName() + "」相关的约定记忆或已保存提醒。";
            }
            if (!promises.isEmpty()) {
                sb.append("有效约定记忆：\n");
                for (Memory m : promises.stream().limit(10).toList()) {
                    sb.append("- 记忆#").append(m.getId()).append(" ").append(m.getContent());
                    if (m.getEventTime() != null) {
                        sb.append("（事件时间 ").append(DISPLAY_TIME.format(m.getEventTime())).append("）");
                    }
                    sb.append('\n');
                }
            }
            if (!reminders.isEmpty()) {
                sb.append("已保存提醒：\n");
                for (Reminder r : reminders.stream().limit(10).toList()) {
                    sb.append("- 提醒#").append(r.getId()).append(" 「").append(r.getTitle()).append("」 ")
                            .append(DISPLAY_TIME.format(r.getRemindAt()))
                            .append(" [").append(statusLabel(r.getStatus())).append("]");
                    if (r.getSourceText() != null && !r.getSourceText().isBlank()) {
                        sb.append(" 依据：").append(truncate(r.getSourceText(), 80));
                    }
                    sb.append('\n');
                }
            }
            record("list_contact_agreements", "全部",
                    "约定 " + promises.size() + " 条，提醒 " + reminders.size() + " 条");
            return sb.toString().trim();
        }

        @Tool(name = "get_contact_profile",
                description = "查询该联系人的基础资料（称呼、平台、资料字段）以及有效记忆的分类数量。")
        public String getContactProfile() {
            List<Memory> active = memoryRepository.findByContactIdAndValidUntilIsNull(contact.getId());
            Map<String, Integer> byCategory = new LinkedHashMap<>();
            for (Memory m : active) {
                String key = m.getCategory() == null ? "other" : m.getCategory().name();
                byCategory.merge(key, 1, Integer::sum);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("联系人：").append(contact.getName());
            if (contact.getPlatform() != null) sb.append("（平台 ").append(contact.getPlatform()).append("）");
            sb.append("\n有效记忆 ").append(active.size()).append(" 条");
            if (!byCategory.isEmpty()) {
                sb.append("：").append(byCategory.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .reduce((a, b) -> a + ", " + b).orElse(""));
            }
            if (contact.getProfile() != null && !contact.getProfile().isBlank()) {
                sb.append("\n资料字段：").append(truncate(contact.getProfile().replaceAll("\\s+", " "), 400));
            }
            if (contact.getCreatedAt() != null) {
                sb.append("\n添加时间：").append(DISPLAY_TIME.format(contact.getCreatedAt()));
            }
            String result = sb.toString().trim();
            record("get_contact_profile", contact.getName(), "记忆 " + active.size() + " 条");
            return result;
        }

        @Tool(name = "propose_reminder",
                description = "生成一条待用户确认的提醒提案（不会直接写入数据库）。"
                        + "user 需要在界面上点击确认后才会真正创建提醒；"
                        + "eventTime 必须是带时区的 ISO 8601 时间，如 2026-12-25T19:00:00+08:00。")
        public String proposeReminder(
                @ToolParam(description = "提醒标题，简短说明要提醒什么事") String title,
                @ToolParam(description = "事件发生时间，ISO 8601 带时区字符串") String eventTime,
                @ToolParam(description = "原始依据或补充说明（可选）", required = false) String sourceText) {
            String cleanTitle = title == null ? "" : title.trim();
            if (cleanTitle.isEmpty()) {
                record("propose_reminder", "（空标题）", "标题不能为空");
                return "提醒标题不能为空，请向用户确认要提醒什么。";
            }
            if (cleanTitle.length() > 200) cleanTitle = cleanTitle.substring(0, 200);
            Instant parsed = parseEventTime(eventTime);
            if (parsed == null) {
                record("propose_reminder", cleanTitle + " / " + eventTime,
                        "无法解析时间，未生成提案");
                return "无法解析 eventTime「" + eventTime
                        + "」。请向用户确认具体日期和时刻后，用带时区的 ISO 8601 格式（如 2026-12-25T19:00:00+08:00）重试。";
            }
            Instant now = Instant.now();
            if (!parsed.isAfter(now.plusSeconds(60))) {
                record("propose_reminder", cleanTitle + " / " + eventTime,
                        "时间已过去或过近，未生成提案");
                return "事件时间已经过去或离现在不足 1 分钟，不能创建提醒；请向用户确认一个更晚的未来时间。";
            }
            for (ReminderProposal existing : proposals) {
                if (existing.title().equals(cleanTitle) && existing.eventTime().equals(parsed)) {
                    record("propose_reminder", cleanTitle + " / " + eventTime, "已存在相同提案");
                    return "该提醒提案已存在（" + DISPLAY_TIME.format(parsed)
                            + "），等待用户确认，不要重复生成。";
                }
            }
            String cleanSource = sourceText == null ? null : truncate(sourceText.trim(), 300);
            if (cleanSource != null && cleanSource.isBlank()) cleanSource = null;
            Instant remindAt = parsed.minusSeconds(30 * 60);
            if (remindAt.isBefore(now.plusSeconds(30))) {
                remindAt = now.plusSeconds(30);
            }
            proposals.add(new ReminderProposal(contact.getId(), cleanTitle, parsed, remindAt, cleanSource));
            String summary = "「" + cleanTitle + "」事件 " + DISPLAY_TIME.format(parsed)
                    + "，提醒 " + DISPLAY_TIME.format(remindAt);
            record("propose_reminder", cleanTitle + " / " + eventTime, "生成待确认提案");
            return "已生成待确认提醒提案：" + summary
                    + "。提醒尚未创建，必须由用户在界面上点击「确认创建」后才会保存；"
                    + "请告诉用户查看下方提醒提案并确认，不要说已经创建成功。";
        }
    }

    /** Parse ISO 8601 instant/offset/local datetime/date; returns null when unparseable. */
    static Instant parseEventTime(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException ignored) {}
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDateTime.parse(s.replace(' ', 'T')).atZone(SHANGHAI).toInstant();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDate.parse(s).atStartOfDay(SHANGHAI).toInstant();
        } catch (DateTimeParseException ignored) {}
        return null;
    }

    private static String statusLabel(String status) {
        if (status == null) return "未知";
        return switch (status) {
            case "pending" -> "待确认";
            case "confirmed" -> "已确认";
            case "triggered" -> "已触发";
            case "dismissed" -> "已忽略";
            default -> status;
        };
    }

    static String truncate(String value, int max) {
        if (value == null) return "";
        String s = value.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
