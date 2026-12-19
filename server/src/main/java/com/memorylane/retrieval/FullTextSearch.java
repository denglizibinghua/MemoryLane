package com.memorylane.retrieval;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PostgreSQL tsvector 全文搜索。
 *
 * <p>中文按字符 bigram 组合为 OR 查询（每个 bigram 内部用 AND），
 * 避免把整句每个汉字都要求命中导致自然语言问题全部漏检；
 * ASCII 词按前缀匹配。通过 {@code ts_rank(fts, query, 1)} 计算排名。
 */
@Component
@RequiredArgsConstructor
public class FullTextSearch {

    private final JdbcTemplate jdbc;

    /**
     * 全文检索记忆。
     *
     * @param query     用户搜索词
     * @param contactId 联系人 ID（null = 全局搜索）
     * @param limit     最大返回数
     */
    public List<SearchResult> search(String query, Long contactId, int limit) {
        String tsQuery = toTsQuery(query);
        if (tsQuery.isEmpty()) return List.of();

        StringBuilder sql = new StringBuilder("""
                SELECT m.id, m.content, m.category::text, m.confidence,
                       m.contact_id, c.name AS contact_name,
                       ts_rank(m.fts, to_tsquery('simple', ?), 1) AS score
                FROM memories m
                JOIN contacts c ON c.id = m.contact_id
                WHERE m.fts @@ to_tsquery('simple', ?)
                  AND m.valid_until IS NULL
                """);

        if (contactId != null) {
            sql.append(" AND m.contact_id = ?");
        }
        sql.append(" ORDER BY score DESC, m.id ASC LIMIT ?");

        Object[] params;
        if (contactId != null) {
            params = new Object[]{tsQuery, tsQuery, contactId, limit};
        } else {
            params = new Object[]{tsQuery, tsQuery, limit};
        }

        return jdbc.query(sql.toString(), ps -> {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
        }, (rs, rowNum) -> new SearchResult(
                "memory",
                rs.getString("content"),
                rs.getDouble("score"),
                rs.getString("category"),
                rs.getLong("id"),
                rs.getLong("contact_id"),
                rs.getString("contact_name"),
                "fulltext"
        ));
    }

    /**
     * 把用户输入转为 tsquery：
     * <ul>
     *   <li>连续中文按 bigram 切分，每个 bigram 内部用 AND（如 {@code (火 & 锅)}），
     *       多个 bigram 之间用 OR；单字保留为单字 token。</li>
     *   <li>ASCII 字母数字词转为小写；长度 ≥2 时加 {@code :*} 前缀匹配。</li>
     * </ul>
     * 例："周末一起吃火锅吗？" → "(周 & 末) | (末 & 一) | ... | (火 & 锅) | ..."
     * 只要命中任意相邻两字组合即可召回，再由 ts_rank 排序。
     */
    static String toTsQuery(String query) {
        if (query == null || query.isBlank()) return "";
        Set<String> terms = new LinkedHashSet<>();
        StringBuilder cjk = new StringBuilder();
        StringBuilder ascii = new StringBuilder();

        for (int i = 0; i < query.length(); ) {
            int cp = query.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                flushAscii(ascii, terms);
                cjk.appendCodePoint(cp);
            } else if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9')) {
                flushCjk(cjk, terms);
                ascii.appendCodePoint(Character.toLowerCase(cp));
            } else {
                flushCjk(cjk, terms);
                flushAscii(ascii, terms);
            }
        }
        flushCjk(cjk, terms);
        flushAscii(ascii, terms);

        if (terms.isEmpty()) return "";
        return String.join(" | ", terms);
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF);
    }

    private static void flushAscii(StringBuilder ascii, Set<String> terms) {
        if (ascii.length() == 0) return;
        String word = ascii.toString();
        ascii.setLength(0);
        terms.add(word.length() >= 2 ? word + ":*" : word);
    }

    private static void flushCjk(StringBuilder cjk, Set<String> terms) {
        if (cjk.length() == 0) return;
        String run = cjk.toString();
        cjk.setLength(0);
        if (run.length() == 1) {
            terms.add(run);
            return;
        }
        for (int i = 0; i < run.length() - 1; i++) {
            terms.add("(" + run.charAt(i) + " & " + run.charAt(i + 1) + ")");
        }
    }
}
