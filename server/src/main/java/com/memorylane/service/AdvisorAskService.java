package com.memorylane.service;

import com.memorylane.entity.Contact;
import com.memorylane.repository.ContactRepository;
import com.memorylane.service.AdvisorToolService.ContactToolSession;
import com.memorylane.service.AdvisorToolService.ReminderProposal;
import com.memorylane.service.AdvisorToolService.ToolCall;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 资料查询助手：通过 Spring AI 工具调用只读查询单个联系人的资料/记忆/约定，
 * 并把“创建提醒”限制为生成待确认提案（由前端展示并由用户确认后创建）。
 */
@Slf4j
@Service
public class AdvisorAskService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter NOW_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEE").withZone(SHANGHAI);

    private final ChatClient chatClient;
    private final ContactRepository contactRepository;
    private final AdvisorToolService toolService;

    public AdvisorAskService(ChatClient chatClient,
                             ContactRepository contactRepository,
                             AdvisorToolService toolService) {
        this.chatClient = chatClient;
        this.contactRepository = contactRepository;
        this.toolService = toolService;
    }

    public record AskResult(
            String answer,
            List<ToolCall> toolCalls,
            List<ReminderProposal> reminderProposals,
            String error
    ) {}

    public AskResult ask(Long contactId, String question) {
        Contact contact = contactRepository.findById(contactId)
                .orElseThrow(() -> new IllegalArgumentException("联系人不存在"));
        ContactToolSession tools = toolService.createSession(contact);

        String systemPrompt = """
                你是 MemoryLane 的资料查询助手，只能查询当前联系人「%s」的资料，不能查询或编造其他联系人的信息。
                你可以使用只读工具：查询联系人资料、检索该联系人的有效记忆、列出约定与提醒。
                回答规则：
                1. 只依据工具返回的数据回答；引用记忆时写「记忆#编号」；没有查到就明确说没有记录，不要猜测或编造。
                2. 用户要求创建提醒时，只能调用 propose_reminder 生成待确认提案，绝不能声称已经创建成功；
                   要告诉用户查看下方的提醒提案并点击确认。
                3. 如果用户没有给出明确日期/时刻，先向用户确认具体时间，不要自己编造时间。
                4. 用简洁自然的中文直接回答，不要输出 JSON。
                当前时间（北京时间）：%s
                """.formatted(contact.getName(), NOW_FORMAT.format(OffsetDateTime.now(SHANGHAI)));

        try {
            String answer = chatClient.prompt()
                    .system(systemPrompt)
                    .user(question)
                    .tools(tools)
                    .call()
                    .content();
            String clean = answer == null ? "" : answer.trim();
            return new AskResult(clean.isEmpty() ? "模型没有返回内容，请重试。" : clean,
                    tools.calls(), tools.proposals(), null);
        } catch (Exception e) {
            log.error("Advisor ask failed for contact={}", contactId, e);
            String msg = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage() : e.getClass().getSimpleName();
            if (msg.length() > 200) msg = msg.substring(0, 200) + "…";
            return new AskResult(null, tools.calls(), tools.proposals(), "AI 调用失败：" + msg);
        }
    }
}
