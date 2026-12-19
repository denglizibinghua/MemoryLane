package com.memorylane.service;

import com.memorylane.service.AdvisorIntentClassifier.Intent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdvisorIntentClassifierTest {

    @Test
    void explicitNeedOverridesAutomaticClassification() {
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve("chat", "她有什么忌口吗？", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve("fact", "周末有空吗？", List.of()));
        assertEquals(Intent.REPLY, AdvisorIntentClassifier.resolve("reply", "哈哈哈", List.of()));
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve("闲聊", "随便", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve("查事实", "随便", List.of()));
    }

    @Test
    void thirdPersonQuestionsRouteToFact() {
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve(null, "她有什么忌口吗？", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve("auto", "他开什么车？", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve(null, "她现在住在哪里？", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve(null, "TA下周三有什么安排", List.of()));
        assertEquals(Intent.FACT, AdvisorIntentClassifier.resolve(null, "帮我查一下对方喜欢喝什么咖啡", List.of()));
    }

    @Test
    void casualLinesRouteToChat() {
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve(null, "哈哈哈", List.of()));
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve(null, "晚安～", List.of()));
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve(null, "今天好累啊", List.of()));
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve(null, "在吗？", List.of()));
        assertEquals(Intent.CHAT, AdvisorIntentClassifier.resolve(null, "我最近有点累", List.of()));
    }

    @Test
    void messagesToReplyStayOnReplyPath() {
        assertEquals(Intent.REPLY, AdvisorIntentClassifier.resolve(null, "周末有空吗？", List.of()));
        assertEquals(Intent.REPLY, AdvisorIntentClassifier.resolve(null, "你还记得上次说的那件事吗？", List.of()));
        assertEquals(Intent.REPLY, AdvisorIntentClassifier.resolve(null, "下周一起去青岛玩吧，我订了民宿", List.of()));
    }
}
