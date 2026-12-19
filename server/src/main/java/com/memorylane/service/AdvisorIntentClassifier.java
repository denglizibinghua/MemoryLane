package com.memorylane.service;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 军师需求路由：把一次请求归到「闲聊 / 查事实 / 生成回复」之一。
 *
 * <p>默认模式（auto）使用可解释的轻量规则，不额外调用模型：
 * 明确以第三方（她/他/TA/对方）为主语并带疑问词的请求归为「查事实」；
 * 简短寒暄、应答或情绪表达归为「闲聊」；其余默认「生成回复」。
 * 调用方也可以显式传入 need 覆盖自动判断。
 */
public final class AdvisorIntentClassifier {

    public enum Intent {
        CHAT, FACT, REPLY
    }

    private static final Pattern THIRD_PERSON = Pattern.compile("(她|他|TA|ta|Ta|对方)");
    private static final Pattern QUESTION = Pattern.compile(
            "(吗|呢|？|\\?|什么|啥|哪|谁|几|多少|怎么|是不是|有没有|记不记得|知不知道|何时|多久|干嘛|做什么)");
    private static final Pattern LOOKUP_REQUEST = Pattern.compile(
            "^(帮我|请|麻烦)?(查一下|查查|找一下|回忆一下|想想|告诉我).*");
    private static final Pattern CHAT_ONLY = Pattern.compile(
            "^(在吗|在不在|哈+|嘿+|嗨|hello|hi|嗯+|哦+|噢+|好的?|行|可以|谢谢|多谢|晚安|早安|早|"
                    + "吃了吗|在干嘛|干嘛呢|忙吗|我最近.*|今天.*|累死了|好累|好烦|好开心|开心|难过|"
                    + "无聊|困了|睡了|ok|OK|收到)[。.!！?？~～…]*$");

    private AdvisorIntentClassifier() {}

    /**
     * @param requestedNeed 显式需求：auto/chat/fact/reply（也接受中文别名），可空
     * @param lastMessage   对方最近一条消息或用户当前输入
     * @param recentContext 最近上下文（当前规则未使用，保留给未来的指代判定）
     */
    public static Intent resolve(String requestedNeed, String lastMessage, List<String> recentContext) {
        Intent explicit = parseExplicit(requestedNeed);
        if (explicit != null) {
            return explicit;
        }
        return classify(lastMessage);
    }

    static Intent parseExplicit(String need) {
        if (need == null || need.isBlank()) return null;
        return switch (need.trim().toLowerCase()) {
            case "chat", "chitchat", "闲聊" -> Intent.CHAT;
            case "fact", "factual", "query", "查事实" -> Intent.FACT;
            case "reply", "generate", "生成回复", "回复" -> Intent.REPLY;
            default -> null;
        };
    }

    static Intent classify(String text) {
        if (text == null) return Intent.REPLY;
        String s = text.trim();
        if (s.isEmpty()) return Intent.REPLY;

        // A question about a third person (the contact) is a fact lookup.
        boolean thirdPersonQuestion = THIRD_PERSON.matcher(s).find()
                && QUESTION.matcher(s).find()
                && (s.length() <= 40 || LOOKUP_REQUEST.matcher(s).find());
        if (thirdPersonQuestion) return Intent.FACT;
        if (LOOKUP_REQUEST.matcher(s).find() && QUESTION.matcher(s).find()) return Intent.FACT;

        // Short, low-information or purely emotional lines are casual chat.
        if (s.length() <= 20 && CHAT_ONLY.matcher(s).matches()) return Intent.CHAT;

        return Intent.REPLY;
    }
}
