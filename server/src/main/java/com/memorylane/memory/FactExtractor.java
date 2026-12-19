package com.memorylane.memory;

import com.memorylane.service.PromptTemplateService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 结构化记忆提取器。
 * <p>使用 LLM 从重要的聊天消息中提取六类结构化记忆：
 * promise / personal_info / preference / event / persona / relationship。
 *
 * <p>输出 {@link ExtractedFact} 列表，每条包含类别、内容和置信度。
 *
 * <p>系统提示词来自 {@link PromptTemplateService}（key={@code pipeline.system}），
 * 用户提示词来自 key={@code fact_extractor.user}，占位符 {@code {messages}} 替换为
 * 消息行列表。模板修改即时生效，无需重启。
 */
@Component
public class FactExtractor {

    private final ChatClient chatClient;
    private final PromptTemplateService promptTemplateService;

    public FactExtractor(ChatClient chatClient, PromptTemplateService promptTemplateService) {
        this.chatClient = chatClient;
        this.promptTemplateService = promptTemplateService;
    }

    /**
     * 从消息中提取结构化事实。
     *
     * @param messages 已筛选的重要消息，每项格式为 "speaker:content"
     * @return LLM 返回的 JSON 字符串
     */
    public String extract(List<String> messages) {
        String system = promptTemplateService.getTemplate("pipeline.system");
        String userTemplate = promptTemplateService.getTemplate("fact_extractor.user");
        String input = String.join("\n", messages);
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        String prompt = userTemplate.replace("{messages}", input)
                + "\n\n补充字段（可选）：若某条事实包含明确的事件发生/计划时间，"
                + "请在对应对象中额外输出 eventTime（ISO 8601 带时区，例如 2026-12-25T19:00:00+08:00）；"
                + "没有明确时间或无法确定时输出 null，不要猜测。当前时间：" + now;
        return chatClient.prompt()
                .system(system)
                .user(u -> u.text(prompt))
                .call()
                .content();
    }
}
