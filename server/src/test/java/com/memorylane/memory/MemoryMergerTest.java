package com.memorylane.memory;

import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.MemoryCategory;
import com.memorylane.repository.MemoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MemoryMergerTest {

    private MemoryRepository repository;
    private MemoryMerger merger;
    private Contact contact;
    private final List<Memory> active = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong();

    @BeforeEach
    void setUp() {
        repository = mock(MemoryRepository.class);
        merger = new MemoryMerger(repository);
        contact = Contact.builder().id(1L).name("苏晚晴").platform("wechat").build();
        when(repository.save(any(Memory.class))).thenAnswer(inv -> {
            Memory m = inv.getArgument(0);
            if (m.getId() == null) {
                m.setId(ids.incrementAndGet());
            }
            if (!active.contains(m)) active.add(m);
            return m;
        });
        when(repository.findByContactIdAndCategoryAndValidUntilIsNull(eq(1L), anyString()))
                .thenAnswer(inv -> active.stream()
                        .filter(m -> m.getValidUntil() == null)
                        .filter(m -> m.getCategory().name().equalsIgnoreCase(inv.getArgument(1)))
                        .toList());
    }

    @Test
    void planDoesNotInvalidateCurrentLocation() {
        Instant t1 = Instant.parse("2026-03-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-11-05T00:00:00Z");
        Instant t3 = Instant.parse("2026-12-02T00:00:00Z");

        List<Memory> first = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "苏晚晴在青岛工作。", 0.9)),
                contact, new Long[]{1L}, t1);
        Memory qingdao = first.get(0);
        assertEquals(1, active.size());
        assertNull(qingdao.getValidUntil());

        List<Memory> second = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "苏晚晴已经搬到上海工作和生活。", 0.95)),
                contact, new Long[]{2L}, t2);
        Memory shanghai = second.get(0);
        assertEquals(t2, qingdao.getValidUntil());
        assertEquals(shanghai.getId(), qingdao.getSupersededBy());
        assertNull(shanghai.getValidUntil());

        // Even if the extractor misclassifies the plan as personal_info, it must not supersede Shanghai.
        List<Memory> third = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "苏晚晴计划年底回青岛看望父母。", 0.85)),
                contact, new Long[]{3L}, t3);
        Memory plan = third.get(0);
        assertNull(shanghai.getValidUntil(), "plan must not invalidate current residence");
        assertNull(plan.getValidUntil());
        assertFalse(Boolean.TRUE.equals(plan.getNeedsReview()));
        assertEquals(t2, qingdao.getValidUntil(), "old Qingdao row stays expired");
    }

    @Test
    void ambiguousSameTopicConflictKeepsBothAndFlagsReview() {
        Instant t1 = Instant.parse("2026-07-11T00:00:00Z");
        Instant t2 = Instant.parse("2026-10-30T00:00:00Z");
        List<Memory> first = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "陆子昂养了一只叫豆包的柯基犬。", 0.9)),
                contact, new Long[]{1L}, t1);
        Memory dog = first.get(0);
        List<Memory> second = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "陆子昂养了一只叫年糕的橘猫。", 0.85)),
                contact, new Long[]{2L}, t2);
        Memory cat = second.get(0);
        assertNull(dog.getValidUntil(), "insufficient evidence must not expire the old memory");
        assertTrue(Boolean.TRUE.equals(cat.getNeedsReview()));
        assertNotNull(cat.getReviewReason());
    }

    @Test
    void exactDuplicateMergesWithoutNewRow() {
        Instant t1 = Instant.parse("2026-09-01T00:00:00Z");
        List<Memory> first = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.preference, "苏晚晴喜欢喝不加糖的美式咖啡。", 0.85)),
                contact, new Long[]{1L}, t1);
        Memory original = first.get(0);
        List<Memory> second = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.preference, " 苏晚晴喜欢喝不加糖的美式咖啡。 ", 0.85)),
                contact, new Long[]{2L}, t1.plusSeconds(3600));
        assertTrue(second.isEmpty());
        assertEquals(1, active.size());
        assertTrue(original.getConfidence() > 0.85);
    }

    @Test
    void duplicateWithEventTimeFillsMissingEventTimeOnExistingRow() {
        Instant recordTime = Instant.parse("2026-09-01T00:00:00Z");
        Instant eventTime = Instant.parse("2026-09-10T11:00:00Z");
        List<Memory> first = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.event, "苏晚晴去看摄影展。", 0.85)),
                contact, new Long[]{1L}, recordTime);
        Memory original = first.get(0);
        assertNull(original.getEventTime());

        List<Memory> second = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.event, "苏晚晴去看摄影展。", 0.9, eventTime)),
                contact, new Long[]{2L}, recordTime.plusSeconds(3600));
        assertTrue(second.isEmpty());
        assertEquals(1, active.size());
        assertEquals(eventTime, original.getEventTime());

        Instant correctedTime = Instant.parse("2026-09-11T11:00:00Z");
        merger.merge(List.of(
                new ExtractedFact(MemoryCategory.event, "苏晚晴去看摄影展。", 0.9, correctedTime)),
                contact, new Long[]{3L}, recordTime.plusSeconds(7200));
        assertEquals(correctedTime, original.getEventTime(),
                "a newer explicit event time should replace the old one on merge");
    }

    @Test
    void explicitRelocationSupersedesLocationWithZeroBigramOverlap() {
        Instant t1 = Instant.parse("2026-03-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-11-05T00:00:00Z");
        Memory before = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "住在青岛。", 0.9)),
                contact, new Long[]{1L}, t1).get(0);
        Memory after = merger.merge(List.of(
                new ExtractedFact(MemoryCategory.personal_info, "已经搬到上海。", 0.95)),
                contact, new Long[]{2L}, t2).get(0);

        assertEquals(t2, before.getValidUntil());
        assertEquals(after.getId(), before.getSupersededBy());
    }
}
