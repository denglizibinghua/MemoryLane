package com.memorylane.retrieval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FullTextSearchTest {

    @Test
    void naturalLanguageQuestionUsesOrOfBigrams() {
        String q = FullTextSearch.toTsQuery("周末一起吃火锅吗？");
        assertTrue(q.contains("(周 & 末)"));
        assertTrue(q.contains("(火 & 锅)"));
        assertTrue(q.contains(" | "));
        assertFalse(q.contains("周 & 末 & 一"));
    }

    @Test
    void singleWordAndMixedText() {
        assertEquals("(发 & 烧)", FullTextSearch.toTsQuery("发烧"));
        assertEquals("辣", FullTextSearch.toTsQuery("辣"));
        String mixed = FullTextSearch.toTsQuery("lim发烧");
        assertTrue(mixed.contains("lim:*"));
        assertTrue(mixed.contains("(发 & 烧)"));
    }

    @Test
    void punctuationOnlyIsEmpty() {
        assertEquals("", FullTextSearch.toTsQuery("？？！"));
        assertEquals("", FullTextSearch.toTsQuery("   "));
        assertEquals("", FullTextSearch.toTsQuery(null));
    }
}
