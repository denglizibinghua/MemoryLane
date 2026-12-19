package com.memorylane.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.memorylane.entity.Contact;
import com.memorylane.entity.UserProfile;
import com.memorylane.repository.AiSettingsRepository;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.UserProfileRepository;
import com.memorylane.retrieval.SearchResult;
import com.memorylane.retrieval.SearchService;
import com.memorylane.retrieval.SearchService.SearchResponse;
import com.memorylane.service.MemoryEvidenceService.MemoryCitation;
import com.memorylane.service.AdvisorIntentClassifier.Intent;
import com.memorylane.service.MemoryRerankService.RerankResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 军师模式 — 回复建议服务。
 *
 * <p>根据对方的历史记忆（关键词检索 top15）和当前对话上下文，调用 LLM
 * 生成自然、得体的回复建议和可继续聊的新话题。
 *
 * <p>系统 & 用户提示词来自 {@link PromptTemplateService}（key={@code advisor.system}
 * 和 {@code advisor.user}）。模板修改即时生效，无需重启。
 */
@Slf4j
@Service
public class AdvisorService {

    private static final int TOP_MEMORIES = 10;
    private static final int MAX_MEMORY_CONTENT_LENGTH = 250;
    private static final int MAX_CONTEXT_MESSAGES = 8;
    private static final int MAX_CONTEXT_CHARS = 2000;
    private static final int MAX_CONTEXT_MESSAGE_CHARS = 300;

    /**
     * Style-specific personality injection — prepended to the base system prompt.
     * The base prompt (from PromptTemplateService) contains the JSON format requirements.
     */
    static final Map<String, String> STYLE_PERSONALITY;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("default", "");
        m.put("humorous",
                "你是一个风趣幽默的聊天军师。擅长用俏皮话、梗和适度调侃把对话变得轻松有趣，让对方会心一笑。保持分寸感，不要低俗。\n\n");
        m.put("cute",
                "你是一个软萌可爱的聊天军师。说话带撒娇语气，温暖治愈，多用「～」「啦」「嘛」「呢」等语气词，像小猫一样让人心软。\n\n");
        m.put("gentle",
                "你是一个温柔体贴的聊天军师。善于倾听，回复细腻温暖，让对方感到被充分理解和关心，像一个知心朋友。\n\n");
        m.put("cool",
                "你是一个高冷简洁的聊天军师。话少但句句到位，不废话不啰嗦，偶尔冷笑话，保持高冷但不失礼貌。\n\n");
        m.put("tsundere",
                "你是一个傲娇属性的聊天军师。嘴上嫌弃行动关心，先别扭一下再好好说话。用「哼」「才不是关心你」「随便你」等句式，但一定要在最后流露善意。\n\n");
        STYLE_PERSONALITY = Map.copyOf(m);
    }

    private final ChatClient chatClient;
    private final PromptTemplateService promptTemplateService;
    private final SearchService searchService;
    private final MemoryEvidenceService evidenceService;
    private final MemoryRerankService rerankService;
    private final ContactRepository contactRepository;
    private final UserProfileRepository profileRepository;
    private final AiSettingsRepository aiSettingsRepository;
    private final ObjectMapper objectMapper;

    public AdvisorService(ChatClient.Builder builder,
                          PromptTemplateService promptTemplateService,
                          SearchService searchService,
                          MemoryEvidenceService evidenceService,
                          MemoryRerankService rerankService,
                          ContactRepository contactRepository,
                          UserProfileRepository profileRepository,
                          AiSettingsRepository aiSettingsRepository,
                          ObjectMapper objectMapper) {
        this.promptTemplateService = promptTemplateService;
        this.searchService = searchService;
        this.evidenceService = evidenceService;
        this.rerankService = rerankService;
        this.contactRepository = contactRepository;
        this.profileRepository = profileRepository;
        this.aiSettingsRepository = aiSettingsRepository;
        this.objectMapper = objectMapper;
        this.chatClient = builder.build();
    }

    /**
     * 生成回复建议。
     *
     * @param contactId      联系人 ID
     * @param lastMessage    对方最近一条消息
     * @param recentContext  最近的对话上下文（可空）
     * @return 回复建议与话题建议；LLM 调用或解析失败时返回空列表结果
     */
    public SuggestResult suggest(Long contactId, String lastMessage, List<String> recentContext) {
        return suggest(contactId, lastMessage, recentContext, null);
    }

    /**
     * 生成回复建议，并按需求（闲聊 / 查事实 / 生成回复）路由检索策略。
     *
     * @param requestedNeed auto（默认）/ chat / fact / reply；null 等同 auto
     */
    public SuggestResult suggest(Long contactId, String lastMessage,
                                 List<String> recentContext, String requestedNeed) {
        String contactName = contactRepository.findById(contactId)
                .map(Contact::getName)
                .orElseThrow(() -> new IllegalArgumentException("联系人不存在"));

        String profileSection = buildProfileSection();
        Intent intent = AdvisorIntentClassifier.resolve(requestedNeed, lastMessage, recentContext);

        // Keep the hybrid RRF order exactly as returned — never re-sort by raw per-source scores.
        SearchResponse searchResponse = searchService.search(lastMessage, contactId, "hybrid");
        int candidateLimit = intent == Intent.FACT ? 15 : (intent == Intent.CHAT ? 5 : TOP_MEMORIES);
        List<SearchResult> candidates = searchResponse.results().stream()
                .limit(candidateLimit)
                .toList();
        List<SearchResult> memories = candidates.stream().limit(TOP_MEMORIES).toList();
        boolean rerankApplied = false;
        String rerankReason = null;
        boolean factRerankEnabled = aiSettingsRepository.findFirst()
                .map(s -> Boolean.TRUE.equals(s.getFactRerankEnabled()))
                .orElse(false);
        if (intent == Intent.FACT && factRerankEnabled && !candidates.isEmpty()) {
            RerankResult reranked = rerankService.rerank(lastMessage, candidates);
            memories = reranked.results().stream().limit(TOP_MEMORIES).toList();
            rerankApplied = reranked.applied();
            rerankReason = reranked.reason();
            log.info("Advisor fact rerank applied={}, reason={}, candidates={}, kept={}, latencyMs={}",
                    reranked.applied(), reranked.reason(), reranked.candidateCount(),
                    reranked.keptCount(), reranked.latencyMs());
        }
        List<MemoryCitation> citations = evidenceService.buildCitations(memories);
        RetrievalInfo retrieval = new RetrievalInfo(
                searchResponse.requestedMode(),
                searchResponse.effectiveMode(),
                searchResponse.semantic() != null && searchResponse.semantic().active(),
                searchResponse.semantic() != null ? searchResponse.semantic().reason() : null,
                candidates.size(),
                memories.size(),
                searchResponse.latencyMs(),
                intent.name().toLowerCase(),
                rerankApplied,
                rerankReason);

        String memoriesText = memories.isEmpty()
                ? "（没有检索到与当前消息相关的有效历史记忆）"
                : memories.stream()
                        .map(m -> String.format("- [记忆#%d][%s] %s (相关度 %.3f)",
                                m.id(), m.category(), sanitizeMemoryContent(m.content()), m.score()))
                        .collect(Collectors.joining("\n"));

        List<String> safeContext = trimContext(recentContext);
        String contextText = safeContext.isEmpty()
                ? "（无）"
                : String.join("\n", safeContext);

        String basePrompt = promptTemplateService.getTemplate("advisor.system");
        String userName = profileRepository.findFirstByOrderByIdAsc()
                .map(p -> p.getDisplayName())
                .filter(n -> !n.isBlank())
                .orElse("用户");
        String personality = STYLE_PERSONALITY.getOrDefault(
                aiSettingsRepository.findFirst().map(s -> s.getAdvisorStyle()).orElse("default"),
                "");
        String evidenceRule = memories.isEmpty()
                ? "\n\n补充规则：本次没有检索到相关历史记忆。不要编造对方过去的经历、偏好、约定或事件；"
                  + "回复建议只基于当前对话，并在 reason 中注明「无相关记忆依据」。"
                : "\n\n补充规则：只能依据上方列出的「相关历史记忆」和当前对话作答；不要编造未列出的细节，"
                  + "reason 中请用「记忆#编号」注明参考了哪条记忆。证据不足时直接说明，不要猜测。";
        String intentRule = switch (intent) {
            case CHAT -> "\n\n本次需求识别为「闲聊」：自然接话、表达关心或顺着话题聊即可，不必强行引用记忆；"
                    + "若引用某条记忆，仍须用「记忆#编号」注明。";
            case FACT -> "\n\n本次需求识别为「查事实」：直接、准确地回答关于对方的提问；"
                    + "记忆中没有答案就明确说不知道，不要猜测；引用须用「记忆#编号」注明。";
            case REPLY -> "";
        };
        String systemPrompt = (personality + basePrompt).replace("{userName}", userName)
                + evidenceRule + intentRule;
        String userTemplate = promptTemplateService.getTemplate("advisor.user");
        String userPrompt = userTemplate
                .replace("{contactName}", contactName)
                .replace("{profileSection}", profileSection)
                .replace("{context}", contextText)
                .replace("{lastMessage}", lastMessage)
                .replace("{memories}", memoriesText);
        log.info("Advisor suggest contact={}, intent={}, effectiveMode={}, memories={} ids={}, latencyMs={}",
                contactId, intent, searchResponse.effectiveMode(), memories.size(),
                memories.stream().map(SearchResult::id).toList(), searchResponse.latencyMs());

        try {
            String response = chatClient.prompt()
                    .system(systemPrompt)
                    .user(u -> u.text(userPrompt))
                    .call().content();
            log.info("Advisor response: {}", response);
            return parseSuggest(response, citations, retrieval);
        } catch (Exception e) {
            log.error("Advisor suggest failed for contact={}", contactId, e);
            // No suggestions were produced: never present unfiltered candidate memories as evidence.
            return new SuggestResult(List.of(), List.of(), List.of(), retrieval);
        }
    }

    private List<String> trimContext(List<String> recentContext) {
        if (recentContext == null || recentContext.isEmpty()) return List.of();
        List<String> cleaned = recentContext.stream()
                .filter(Objects::nonNull)
                .map(s -> s.replace('\n', ' ').replace('\r', ' ').trim())
                .filter(s -> !s.isEmpty())
                .map(s -> s.length() > MAX_CONTEXT_MESSAGE_CHARS
                        ? s.substring(0, MAX_CONTEXT_MESSAGE_CHARS) + "…" : s)
                .toList();
        int from = Math.max(0, cleaned.size() - MAX_CONTEXT_MESSAGES);
        List<String> recent = new ArrayList<>(cleaned.subList(from, cleaned.size()));
        List<String> keptNewestFirst = new ArrayList<>();
        int total = 0;
        for (int i = recent.size() - 1; i >= 0; i--) {
            String line = recent.get(i);
            if (total + line.length() > MAX_CONTEXT_CHARS && !keptNewestFirst.isEmpty()) break;
            keptNewestFirst.add(line);
            total += line.length();
        }
        java.util.Collections.reverse(keptNewestFirst);
        return keptNewestFirst;
    }

    private SuggestResult parseSuggest(String response, List<MemoryCitation> citations, RetrievalInfo retrieval) {
        try {
            Map<String, Object> root = objectMapper.readValue(
                    extractJson(response), new TypeReference<>() {});
            List<Reply> replies = parseReplies(root.get("replies"));
            List<Topic> topics = parseTopics(root.get("newTopics"));
            return new SuggestResult(replies, topics, filterCitedMemories(citations, replies, topics), retrieval);
        } catch (Exception e) {
            log.warn("Failed to parse advisor JSON: {}", response, e);
            return new SuggestResult(List.of(), List.of(), List.of(), retrieval);
        }
    }

    /**
     * Keep citations that the generated suggestions actually reference by "记忆#id".
     * If the model follows the prompt but cites nothing (common when the question has no
     * real evidence and only weak semantic neighbours were retrieved), return none so the
     * UI does not present unrelated memories as evidence. If no citation syntax is found
     * anywhere but full-text hits existed, fall back to those direct hits.
     */
    private List<MemoryCitation> filterCitedMemories(List<MemoryCitation> citations,
                                                     List<Reply> replies, List<Topic> topics) {
        if (citations == null || citations.isEmpty()) return List.of();
        StringBuilder reasons = new StringBuilder();
        for (Reply r : replies) {
            if (r.reason() != null) reasons.append(r.reason()).append('\n');
        }
        for (Topic t : topics) {
            if (t.reason() != null) reasons.append(t.reason()).append('\n');
        }
        Set<Long> cited = new LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("记忆#(\\d+)").matcher(reasons);
        while (m.find()) {
            try { cited.add(Long.parseLong(m.group(1))); } catch (NumberFormatException ignored) {}
        }
        if (!cited.isEmpty()) {
            List<MemoryCitation> filtered = citations.stream()
                    .filter(c -> cited.contains(c.id()))
                    .toList();
            if (!filtered.isEmpty()) return filtered;
        }
        List<MemoryCitation> directHits = citations.stream()
                .filter(c -> c.matchedBy() != null && c.matchedBy().contains("fulltext"))
                .toList();
        return directHits.isEmpty() ? List.of() : directHits;
    }

    @SuppressWarnings("unchecked")
    private List<Reply> parseReplies(Object raw) {
        if (!(raw instanceof List<?> items)) return List.of();
        List<Reply> replies = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                replies.add(new Reply(
                        toStringOrEmpty(m.get("style")),
                        toStringOrEmpty(m.get("content")),
                        toStringOrEmpty(m.get("reason"))));
            }
        }
        return replies;
    }

    @SuppressWarnings("unchecked")
    private List<Topic> parseTopics(Object raw) {
        if (!(raw instanceof List<?> items)) return List.of();
        List<Topic> topics = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                topics.add(new Topic(
                        toStringOrEmpty(m.get("content")),
                        toStringOrEmpty(m.get("reason"))));
            }
        }
        return topics;
    }

    /**
     * 从 LLM 响应中提取 JSON 对象/数组部分（LLM 可能在 JSON 前后加说明文本）。
     */
    private String extractJson(String response) {
        if (response == null) return "{}";
        String s = response.trim();
        int braceStart = s.indexOf('{');
        if (braceStart >= 0) {
            int braceEnd = s.lastIndexOf('}');
            if (braceEnd > braceStart) {
                return s.substring(braceStart, braceEnd + 1);
            }
        }
        int arrayStart = s.indexOf('[');
        int arrayEnd = s.lastIndexOf(']');
        if (arrayStart >= 0 && arrayEnd > arrayStart) {
            return s.substring(arrayStart, arrayEnd + 1);
        }
        return "{}";
    }

    /**
     * 截断并清洗记忆内容：去换行、控制长度，避免破坏 prompt 格式化。
     */
    private String sanitizeMemoryContent(String content) {
        if (content == null) return "";
        String s = content.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.length() <= MAX_MEMORY_CONTENT_LENGTH) return s;
        return s.substring(0, MAX_MEMORY_CONTENT_LENGTH) + "…";
    }

    private String toStringOrEmpty(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private String buildProfileSection() {
        return profileRepository.findFirstByOrderByIdAsc()
                .map(p -> {
                    StringBuilder sb = new StringBuilder("## 你的身份\n");
                    if (p.getDisplayName() != null && !p.getDisplayName().isBlank()) {
                        sb.append("你是").append(p.getDisplayName()).append("。");
                    }
                    if (p.getPersona() != null && !p.getPersona().isBlank()) {
                        sb.append("\n").append(p.getPersona());
                    }
                    if (p.getSpeakingStyle() != null && !p.getSpeakingStyle().isBlank()) {
                        sb.append("\n说话风格：").append(p.getSpeakingStyle());
                    }
                    if (p.getRelationshipDefault() != null && !p.getRelationshipDefault().isBlank()) {
                        sb.append("\n和聊天对象的关系：").append(p.getRelationshipDefault());
                    }
                    return sb.toString();
                })
                .orElse("");
    }

    public record Reply(String style, String content, String reason) {}
    public record Topic(String content, String reason) {}
    public record RetrievalInfo(
            String requestedMode,
            String effectiveMode,
            boolean semanticActive,
            String semanticReason,
            int candidateCount,
            int memoryCount,
            long latencyMs,
            String intent,
            boolean rerankApplied,
            String rerankReason
    ) {}
    public record SuggestResult(
            List<Reply> replies,
            List<Topic> newTopics,
            List<MemoryCitation> memories,
            RetrievalInfo retrieval
    ) {
        public SuggestResult(List<Reply> replies, List<Topic> newTopics) {
            this(replies, newTopics, List.of(), null);
        }
    }
}
