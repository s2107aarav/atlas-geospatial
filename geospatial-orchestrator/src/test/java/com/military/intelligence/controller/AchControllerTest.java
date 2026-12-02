package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AchControllerTest {
    @Test
    void missingEvidenceIsBadRequestAndQuarantineIsUnprocessable() {
        var ach = mock(AchService.class);
        var controller = new AchController(ach, mock(InvestigationRepository.class), mock(JournalService.class));
        UUID hid = UUID.randomUUID(), eid = UUID.randomUUID();
        assertEquals(400, controller.rate(hid, Map.of()).getStatusCode().value());
        verifyNoInteractions(ach);
        when(ach.rate(eq(hid), eq(eid), any(), any(), any())).thenThrow(new IllegalStateException("quarantined: unverified evidence"));
        assertEquals(422, controller.rate(hid, Map.of("evidenceId", eid.toString())).getStatusCode().value());
    }
}
