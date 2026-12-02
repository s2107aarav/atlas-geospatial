package com.military.intelligence.service;

import com.military.intelligence.repository.RequirementRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class RequirementServiceTest {

    private RequirementService service() {
        var repo = Mockito.mock(RequirementRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(repo.findById(any())).thenAnswer(i -> {
            var r = new com.military.intelligence.domain.Requirement();
            r.setId((UUID) i.getArgument(0));
            r.setStatus("OPEN");
            return java.util.Optional.of(r);
        });
        return new RequirementService(repo);
    }

    @Test
    void createNormalizesCodeAndDefaultsOpen() {
        var r = service().create(UUID.randomUUID(), "ir-001", "Did it expand?", "a");
        assertEquals("IR-001", r.getCode());
        assertEquals("OPEN", r.getStatus());
    }

    @Test
    void blankCodeOrQuestionRejected() {
        var s = service();
        assertThrows(IllegalArgumentException.class,
                () -> s.create(UUID.randomUUID(), " ", "Q?", "a"));
        assertThrows(IllegalArgumentException.class,
                () -> s.create(UUID.randomUUID(), "IR-1", "  ", "a"));
    }

    @Test
    void onlyAnalystSetsStatus() {
        var s = service();
        var r = s.setStatus(UUID.randomUUID(), "PARTIAL", "analyst-1");
        assertEquals("PARTIAL", r.getStatus());
        assertThrows(IllegalArgumentException.class,
                () -> s.setStatus(UUID.randomUUID(), "DONE", "a"));
    }
}
