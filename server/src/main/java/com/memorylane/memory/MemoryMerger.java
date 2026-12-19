package com.memorylane.memory;

import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.MemoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 记忆合并器 — 新记忆与已有记忆的去重 / 冲突处理。
 *
 * <p>策略：
 * <ul>
 *   <li>精确匹配 / 高相似 → 合并到旧记忆，提升置信度</li>
 *   <li>计划 / 打算类事实（"计划回青岛"）→ 只新增，不作废当前状态</li>
 *   <li>有明确替换证据（"已搬到""现在""不再"等，或旧记忆带"以前/之前"）
 *       且属于可变化类别（个人信息/偏好/关系）→ 旧记忆写入 valid_until 和 superseded_by</li>
 *   <li>证据不足的话题重叠 → 新旧都保留有效，新记忆标记 needs_review 待人工确认</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemoryMerger {

    private static final Set<MemoryCategory> STATEFUL_CATEGORIES = EnumSet.of(
            MemoryCategory.personal_info, MemoryCategory.preference, MemoryCategory.relationship);

    private static final Pattern PLAN_MARKER = Pattern.compile(
            "(计划|打算|准备|想要|想去|想回|要回|预计|希望|明年|下个月|下月|月底|年底|寒假|暑假|以后|将来|即将|下次|过几天)");
    private static final Pattern PAST_MARKER = Pattern.compile("(以前|过去|之前|曾经|原来|原先)");
    private static final Pattern CHANGE_CUE = Pattern.compile(
            "(搬到|搬去|搬回|搬走|搬迁|不再|改成|改为|换了|换到|换工作|离职|辞职|毕业|考上|入职|结婚|离婚|分手|和好|现在|目前|已经|新工作|新城市|新地址)");
    private static final Pattern RELOCATION_CUE = Pattern.compile("(搬到|搬去|搬回|搬走|搬迁)");
    private static final Pattern LOCATION_STATE = Pattern.compile("(住在|家住|生活在|在.{0,8}(工作|生活|上学|读书|定居))");

    private static final double SIMILAR_THRESHOLD = 0.6;
    private static final double STRONG_CONFLICT_MIN_OVERLAP = 0.05;
    private static final double AMBIGUOUS_CONFLICT_MIN_OVERLAP = 0.2;

    private final MemoryRepository memoryRepository;

    private record Outcome(boolean merged, Memory supersedeOld, boolean needsReview, String reviewReason) {
        static Outcome mergedInto() {
            return new Outcome(true, null, false, null);
        }

        static Outcome insert(boolean review, String reason) {
            return new Outcome(false, null, review, reason);
        }

        static Outcome supersede(Memory old) {
            return new Outcome(false, old, false, null);
        }
    }

    /**
     * 将提取的事实合并进记忆库。
     *
     * @return 本次新建的记忆（需要生成 embedding）；合并进旧记忆的不在其中
     */
    public List<Memory> merge(List<ExtractedFact> facts, Contact contact, Long[] msgIds, Instant now) {
        List<Memory> created = new ArrayList<>();
        for (ExtractedFact fact : facts) {
            MemoryCategory category = fact.category();
            String content = fact.content();
            double confidence = fact.confidence();

            List<Memory> existing = memoryRepository
                    .findByContactIdAndCategoryAndValidUntilIsNull(contact.getId(), category.name().toLowerCase());

            Outcome outcome = resolve(existing, content, fact.eventTime());
            if (outcome.merged()) {
                continue;
            }

            Memory memory = Memory.builder()
                    .contact(contact)
                    .category(category)
                    .content(content)
                    .confidence(confidence)
                    .sourceMsgIds(msgIds)
                    .validFrom(now)
                    .eventTime(fact.eventTime())
                    .needsReview(outcome.needsReview())
                    .reviewReason(outcome.reviewReason())
                    .build();
            memory = memoryRepository.save(memory);

            if (outcome.supersedeOld() != null) {
                Memory old = outcome.supersedeOld();
                old.setValidUntil(now);
                old.setSupersededBy(memory.getId());
                old.setNeedsReview(false);
                old.setReviewReason(null);
                memoryRepository.save(old);
                log.info("Conflict resolved: old #{} expired by new #{}; old='{}', new='{}'",
                        old.getId(), memory.getId(), old.getContent(), content);
            } else if (outcome.needsReview()) {
                log.info("Uncertain conflict: new #{} kept active for review ({})", memory.getId(), outcome.reviewReason());
            } else {
                log.debug("New memory #{}: [{}] {}", memory.getId(), category, content);
            }
            created.add(memory);
        }
        return created;
    }

    private Outcome resolve(List<Memory> existing, String newContent, Instant newEventTime) {
        // ① Exact normalized match
        for (Memory old : existing) {
            if (isExactMatch(old.getContent(), newContent)) {
                bumpConfidence(old, newEventTime);
                return Outcome.mergedInto();
            }
        }
        // ② High bigram similarity (do not fuse a plan with a current-state statement)
        for (Memory old : existing) {
            if (isSimilar(old.getContent(), newContent)
                    && isPlan(old.getContent()) == isPlan(newContent)) {
                bumpConfidence(old, newEventTime);
                log.debug("Merged similar memory #{}: {} → confidence={}",
                        old.getId(), old.getContent(), old.getConfidence());
                return Outcome.mergedInto();
            }
        }
        // ③ Plans never invalidate current facts
        if (isPlan(newContent)) {
            return Outcome.insert(false, null);
        }
        // ④ Strong replacement evidence vs uncertain conflict
        Memory ambiguous = null;
        for (Memory old : existing) {
            double overlap = keywordOverlap(old.getContent(), newContent);
            boolean stateful = old.getCategory() != null && STATEFUL_CATEGORIES.contains(old.getCategory());
            if (stateful && hasStrongReplaceCue(old.getContent(), newContent)) {
                if (overlap >= STRONG_CONFLICT_MIN_OVERLAP
                        || isRelocationReplacement(old.getContent(), newContent)) {
                    return Outcome.supersede(old);
                }
            }
            if (overlap < STRONG_CONFLICT_MIN_OVERLAP) continue;
            if (overlap >= AMBIGUOUS_CONFLICT_MIN_OVERLAP && ambiguous == null) {
                ambiguous = old;
            }
        }
        if (ambiguous != null) {
            return Outcome.insert(true,
                    "与记忆#" + ambiguous.getId() + "可能冲突，证据不足，未自动覆盖旧记忆");
        }
        return Outcome.insert(false, null);
    }

    private void bumpConfidence(Memory old, Instant newEventTime) {
        double current = old.getConfidence() != null ? old.getConfidence() : 1.0;
        old.setConfidence(Math.min(0.95, current + 0.1));
        if (newEventTime != null) {
            old.setEventTime(newEventTime);
        }
        memoryRepository.save(old);
    }

    /** "住在青岛" → "已经搬到上海" can have zero literal bigram overlap but is a clear relocation. */
    private boolean isRelocationReplacement(String oldContent, String newContent) {
        return oldContent != null && newContent != null
                && RELOCATION_CUE.matcher(newContent).find()
                && LOCATION_STATE.matcher(oldContent).find();
    }

    static boolean isPlan(String content) {
        return content != null && PLAN_MARKER.matcher(content).find();
    }

    private boolean hasStrongReplaceCue(String oldContent, String newContent) {
        if (newContent != null && CHANGE_CUE.matcher(newContent).find()) return true;
        return oldContent != null && newContent != null
                && PAST_MARKER.matcher(oldContent).find() && !PAST_MARKER.matcher(newContent).find();
    }

    private boolean isExactMatch(String a, String b) {
        return normalize(a).equals(normalize(b));
    }

    private String normalize(String text) {
        return text.trim().toLowerCase().replaceAll("\\s+", " ");
    }

    private boolean isSimilar(String oldContent, String newContent) {
        return keywordOverlap(oldContent, newContent) >= SIMILAR_THRESHOLD;
    }

    /**
     * 计算两段文本的关键词重叠率（中文字符 bigram + ASCII 词）。
     */
    double keywordOverlap(String a, String b) {
        List<String> tokensA = tokenize(a);
        List<String> tokensB = tokenize(b);

        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0;

        int common = 0;
        for (String ta : tokensA) {
            if (tokensB.contains(ta)) common++;
        }
        return (double) common / Math.max(tokensA.size(), tokensB.size());
    }

    /** Tokenize: Chinese → character bigrams, ASCII → whitespace-split words. */
    private List<String> tokenize(String text) {
        String cleaned = text.replaceAll("[^\\u4e00-\\u9fa5a-zA-Z0-9]", "");
        if (cleaned.isEmpty()) return List.of();

        List<String> tokens = new ArrayList<>();
        StringBuilder cjkBuffer = new StringBuilder();
        StringBuilder asciiBuffer = new StringBuilder();

        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                if (asciiBuffer.length() > 0) {
                    for (String w : asciiBuffer.toString().split("\\s+")) {
                        if (!w.isBlank()) tokens.add(w.toLowerCase());
                    }
                    asciiBuffer.setLength(0);
                }
                cjkBuffer.append(c);
            } else {
                if (cjkBuffer.length() > 0) {
                    tokens.addAll(bigrams(cjkBuffer.toString()));
                    cjkBuffer.setLength(0);
                }
                asciiBuffer.append(c);
            }
        }
        if (cjkBuffer.length() > 0) tokens.addAll(bigrams(cjkBuffer.toString()));
        if (asciiBuffer.length() > 0) {
            for (String w : asciiBuffer.toString().split("\\s+")) {
                if (!w.isBlank()) tokens.add(w.toLowerCase());
            }
        }
        return tokens;
    }

    private List<String> bigrams(String s) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < s.length() - 1; i++) {
            result.add(s.substring(i, i + 2));
        }
        if (s.length() <= 2) {
            for (int i = 0; i < s.length(); i++) {
                result.add(String.valueOf(s.charAt(i)));
            }
        }
        return result;
    }
}
