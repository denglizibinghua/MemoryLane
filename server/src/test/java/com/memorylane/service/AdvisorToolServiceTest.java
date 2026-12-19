package com.memorylane.service;

import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.entity.Reminder;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.repository.ReminderRepository;
import com.memorylane.retrieval.SearchResult;
import com.memorylane.retrieval.SearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdvisorToolServiceTest {

    private SearchService searchService;
    private MemoryRepository memoryRepository;
    private ReminderRepository reminderRepository;
    private AdvisorToolService service;
    private Contact contact;

    @BeforeEach
    void setUp() {
        searchService = mock(SearchService.class);
        memoryRepository = mock(MemoryRepository.class);
        reminderRepository = mock(ReminderRepository.class);
        service = new AdvisorToolService(searchService, memoryRepository, reminderRepository);
        contact = Contact.builder().id(1L).name("苏晚晴").platform("wechat")
                .profile("{\"fictional\":true}").build();
    }

    @Test
    void searchMemoriesReturnsIdsAndEventTime() {
        SearchService.SemanticMeta meta = new SearchService.SemanticMeta(false, null, null, "未启用");
        SearchResult hit = new SearchResult("memory", "苏晚晴不吃香菜", 0.9, "preference",
                7L, 1L, "苏晚晴", "fulltext");
        when(searchService.search("香菜", 1L, "hybrid"))
                .thenReturn(new SearchService.SearchResponse("香菜", "hybrid", "keyword",
                        meta, 3, List.of(hit)));
        Instant event = Instant.parse("2026-12-25T11:00:00Z");
        when(memoryRepository.findById(7L)).thenReturn(Optional.of(Memory.builder()
                .id(7L).category(MemoryCategory.preference).content("苏晚晴不吃香菜")
                .eventTime(event).build()));

        var session = service.createSession(contact);
        String result = session.searchContactMemories("香菜");

        assertTrue(result.contains("记忆#7"));
        assertTrue(result.contains("事件时间 2026-12-25 19:00"));
        assertEquals(1, session.calls().size());
        assertEquals("search_contact_memories", session.calls().get(0).tool());
    }

    @Test
    void searchMemoriesHandlesEmptyAndBlankQuery() {
        when(searchService.search(anyString(), anyLong(), anyString()))
                .thenReturn(new SearchService.SearchResponse("x", "hybrid", "keyword",
                        new SearchService.SemanticMeta(false, null, null, null), 1, List.of()));
        var session = service.createSession(contact);

        assertTrue(session.searchContactMemories("不存在的主题").contains("没有找到"));
        assertTrue(session.searchContactMemories("  ").contains("请提供查询关键词"));
    }

    @Test
    void agreementsAndProfileAreScopedToContact() {
        Memory promise = Memory.builder().id(3L).category(MemoryCategory.promise)
                .content("下周三一起看摄影展").eventTime(Instant.parse("2026-12-23T11:00:00Z")).build();
        when(memoryRepository.findByContactIdAndCategoryAndValidUntilIsNull(1L, "promise"))
                .thenReturn(List.of(promise));
        when(reminderRepository.findByContactIdOrderByRemindAtDesc(1L)).thenReturn(List.of(
                Reminder.builder().id(9L).title("看展").remindAt(Instant.parse("2026-12-23T10:30:00Z"))
                        .status("pending").sourceText("下周三一起看摄影展").build()));
        when(memoryRepository.findByContactIdAndValidUntilIsNull(1L)).thenReturn(List.of(
                promise, Memory.builder().id(4L).category(MemoryCategory.preference)
                        .content("喜欢美式咖啡").build()));

        var session = service.createSession(contact);
        String agreements = session.listContactAgreements();
        String profile = session.getContactProfile();

        assertTrue(agreements.contains("记忆#3"));
        assertTrue(agreements.contains("提醒#9"));
        assertTrue(agreements.contains("待确认"));
        assertTrue(profile.contains("苏晚晴"));
        assertTrue(profile.contains("有效记忆 2 条"));
        assertTrue(profile.contains("promise=1"));
    }

    @Test
    void proposeReminderCreatesPendingProposalOnly() {
        String future = OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .plusDays(3).withHour(19).withMinute(0).withSecond(0).withNano(0)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        var session = service.createSession(contact);

        String result = session.proposeReminder("一起看电影", future, "12月25日晚上7点看电影");
        assertEquals(1, session.proposals().size());
        var proposal = session.proposals().get(0);
        assertEquals(1L, proposal.contactId());
        assertEquals("一起看电影", proposal.title());
        assertEquals(Instant.parse(OffsetDateTime.parse(future).toInstant().toString()), proposal.eventTime());
        assertEquals(proposal.eventTime().minusSeconds(1800), proposal.remindAt());
        assertEquals("12月25日晚上7点看电影", proposal.sourceText());
        assertTrue(result.contains("尚未创建"));
        assertTrue(result.contains("确认"));

        // Duplicate proposal is not added twice
        session.proposeReminder("一起看电影", future, null);
        assertEquals(1, session.proposals().size());
    }

    @Test
    void proposeReminderClampsRemindAtToFutureForSoonEvents() {
        String soon = OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .plusMinutes(5).withNano(0)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        var session = service.createSession(contact);

        String result = session.proposeReminder("马上要做的事", soon, null);
        assertTrue(result.contains("待确认"));
        assertEquals(1, session.proposals().size());
        var proposal = session.proposals().get(0);
        assertTrue(proposal.remindAt().isAfter(Instant.now()), "remindAt must not be in the past");
        assertFalse(proposal.remindAt().isAfter(proposal.eventTime()),
                "remindAt must not be after the event");
    }

    @Test
    void proposeReminderRejectsPastAndInvalidTime() {
        var session = service.createSession(contact);

        String past = session.proposeReminder("过去的事", "2020-01-01T10:00:00+08:00", null);
        assertTrue(past.contains("已经过去"));
        assertTrue(session.proposals().isEmpty());

        String invalid = session.proposeReminder("模糊时间", "下周三", null);
        assertTrue(invalid.contains("无法解析"));
        assertTrue(session.proposals().isEmpty());

        String blank = session.proposeReminder(" ", "2030-01-01T10:00:00+08:00", null);
        assertTrue(blank.contains("不能为空"));
        assertNotNull(session.calls());
        assertFalse(session.calls().isEmpty());
    }
}
