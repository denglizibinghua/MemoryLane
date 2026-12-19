package com.memorylane.service;

import com.memorylane.entity.Contact;
import com.memorylane.entity.Memory;
import com.memorylane.entity.Reminder;
import com.memorylane.repository.ContactRepository;
import com.memorylane.repository.MemoryRepository;
import com.memorylane.repository.ReminderRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReminderServiceTest {

    @Test
    void autoDetectedReminderStartsPendingForUserConfirmation() {
        ReminderRepository reminderRepository = mock(ReminderRepository.class);
        MemoryRepository memoryRepository = mock(MemoryRepository.class);
        ContactRepository contactRepository = mock(ContactRepository.class);
        ReminderService service = new ReminderService(
                reminderRepository, memoryRepository, contactRepository);

        Contact contact = Contact.builder().id(7L).name("苏晚晴").build();
        Memory memory = Memory.builder().id(3L).contact(contact).content("下周三一起看展").build();
        when(memoryRepository.findById(3L)).thenReturn(Optional.of(memory));
        when(reminderRepository.save(any(Reminder.class))).thenAnswer(inv -> {
            Reminder r = inv.getArgument(0);
            r.setId(11L);
            return r;
        });

        Instant eventTime = Instant.now().plus(2, ChronoUnit.DAYS);
        var parsed = new TimeExpressionParserService.ParsedTime(
                3L, true, "看展", eventTime, eventTime.minusSeconds(1800), "下周三一起看展");
        var dto = service.createReminder(3L, parsed);

        assertNotNull(dto);
        assertEquals("pending", dto.status());
        assertEquals(7L, dto.contact().id());
        assertEquals(3L, dto.memory().id());
    }

    @Test
    void defaultReminderListIncludesPendingRows() {
        ReminderRepository reminderRepository = mock(ReminderRepository.class);
        MemoryRepository memoryRepository = mock(MemoryRepository.class);
        ContactRepository contactRepository = mock(ContactRepository.class);
        ReminderService service = new ReminderService(
                reminderRepository, memoryRepository, contactRepository);

        Contact contact = Contact.builder().id(7L).name("苏晚晴").build();
        Reminder pending = Reminder.builder()
                .id(21L).contact(contact).title("看展")
                .remindAt(Instant.now().plus(3600, ChronoUnit.SECONDS))
                .status("pending").build();
        when(reminderRepository.findAll(any(org.springframework.data.domain.Sort.class)))
                .thenReturn(java.util.List.of(pending));

        var list = service.getReminders(null, null);
        assertEquals(1, list.size());
        assertEquals("pending", list.get(0).status());
        assertEquals(21L, list.get(0).id());
    }
}
