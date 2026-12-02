package com.military.intelligence.service;

import com.military.intelligence.repository.SignoffRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class SignoffActionServiceTest {

    private SignoffActionService service(boolean gatePass) {
        SignoffService gate = Mockito.mock(SignoffService.class);
        Mockito.when(gate.checklist(any())).thenReturn(Map.of("pass", gatePass, "checks", List.of()));
        SignoffRepository repo = Mockito.mock(SignoffRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        JournalService journal = Mockito.mock(JournalService.class);
        return new SignoffActionService(gate, repo, journal,
                new com.fasterxml.jackson.databind.ObjectMapper());
    }

    @Test
    void passingGateApproves() {
        var s = service(true).decide(UUID.randomUUID(), "analyst-1", "APPROVE", null);
        assertEquals("APPROVED", s.getDecision());
        assertNull(s.getOverrideReason());
    }

    @Test
    void blockedGateNeedsOverrideOrReject() {
        var svc = service(false);
        UUID iid = UUID.randomUUID();
        assertThrows(IllegalStateException.class,
                () -> svc.decide(iid, "analyst-1", "APPROVE", null));
        assertThrows(IllegalStateException.class,
                () -> svc.decide(iid, "analyst-1", "APPROVE", "  "));
        var over = svc.decide(iid, "analyst-1", "APPROVE", "Commander accepts gap risk in writing");
        assertEquals("APPROVED_WITH_OVERRIDE", over.getDecision());
        assertNotNull(over.getOverrideReason());
        var rej = svc.decide(iid, "analyst-1", "REJECT", null);
        assertEquals("REJECTED", rej.getDecision());
    }

    @Test
    void anonymousAndBadDecisionsRejected() {
        var svc = service(true);
        assertThrows(IllegalArgumentException.class,
                () -> svc.decide(UUID.randomUUID(), "  ", "APPROVE", null));
        assertThrows(IllegalArgumentException.class,
                () -> svc.decide(UUID.randomUUID(), "analyst-1", "MAYBE", null));
    }
}
