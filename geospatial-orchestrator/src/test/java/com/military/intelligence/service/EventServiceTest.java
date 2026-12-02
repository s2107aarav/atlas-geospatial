package com.military.intelligence.service;

import com.military.intelligence.repository.TimelineEventRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class EventServiceTest {
    private final UUID iid = UUID.randomUUID();

    private EventService service() {
        var repo = Mockito.mock(TimelineEventRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        var s = new EventService(repo);
        var evidence = Mockito.mock(com.military.intelligence.repository.EvidenceRepository.class);
        Mockito.when(evidence.findById(any())).thenAnswer(invocation -> {
            var e = new com.military.intelligence.domain.Evidence();
            e.setId(invocation.getArgument(0));
            e.setInvestigationId(iid);
            return java.util.Optional.of(e);
        });
        ReflectionTestUtils.setField(s, "evidence", evidence);
        EntityManager em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        ReflectionTestUtils.setField(s, "entityManager", em);
        return s;
    }

    @Test
    void needsTwoEvidenceOrJustification() {
        var s = service();
        assertThrows(IllegalArgumentException.class, () -> s.create(
                iid, "Clearing observed", null, "week", List.of(UUID.randomUUID()), null));

        var withJust = s.create(iid, "Single-source sighting", null,
                "day", List.of(UUID.randomUUID()), "sole FIRMS pixel, flagged uncertain");
        assertEquals("day", withJust.getTimePrecision());

        var withTwo = s.create(iid, "Corroborated clearing", null,
                "week", List.of(UUID.randomUUID(), UUID.randomUUID()), null);
        assertNotNull(withTwo.getId());
    }

    @Test
    void timePrecisionMandatory() {
        var s = service();
        assertThrows(IllegalArgumentException.class, () -> s.create(
                iid, "No precision", null, null,
                List.of(UUID.randomUUID(), UUID.randomUUID()), null));
        assertThrows(IllegalArgumentException.class, () -> s.create(
                iid, "Bad precision", null, "hour",
                List.of(UUID.randomUUID(), UUID.randomUUID()), null));
    }
}
