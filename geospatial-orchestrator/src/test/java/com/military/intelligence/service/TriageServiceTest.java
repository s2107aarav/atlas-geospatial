package com.military.intelligence.service;

import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.domain.TaskStatus;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TriageServiceTest {

    private TriageService serviceWith(StatePayload a, StatePayload b) {
        StateManager states = Mockito.mock(StateManager.class);
        UUID ta = UUID.randomUUID(), tb = UUID.randomUUID();
        Mockito.when(states.getState(ta)).thenReturn(a);
        Mockito.when(states.getState(tb)).thenReturn(b);
        var s = new TriageService(states);
        return s;
    }

    private StatePayload completed(double ndvi, double ndwi, double bright) {
        return new StatePayload(TaskStatus.COMPLETED, null, null,
                Map.of("queryNdvi", ndvi, "queryNdwi", ndwi, "queryBrightness", bright), null);
    }

    @Test
    void reportsDeltasAndAlwaysInsufficientBaseline() {
        UUID ta = UUID.randomUUID(), tb = UUID.randomUUID();
        StateManager states = Mockito.mock(StateManager.class);
        Mockito.when(states.getState(ta)).thenReturn(completed(0.6, 0.1, 500.0));
        Mockito.when(states.getState(tb)).thenReturn(completed(0.2, 0.4, 900.0));
        var out = new TriageService(states).delta(ta, tb);
        assertEquals(-0.4, (Double) out.get("deltaNdvi"), 1e-9);
        assertEquals(0.3, (Double) out.get("deltaNdwi"), 1e-9);
        assertEquals(400.0, (Double) out.get("deltaBrightness"), 1e-9);
        assertEquals("INSUFFICIENT_BASELINE", out.get("verdict"));
        assertEquals(0, out.get("baselinePairs"));
    }

    @Test
    void missingOrIncompleteMissionsRejected() {
        StateManager states = Mockito.mock(StateManager.class);
        UUID ta = UUID.randomUUID(), tb = UUID.randomUUID(), missing = UUID.randomUUID();
        Mockito.when(states.getState(ta)).thenReturn(completed(0.5, 0.0, 100.0));
        Mockito.when(states.getState(tb)).thenReturn(
                new StatePayload(TaskStatus.PROCESSING, null, null, null, null));
        var s = new TriageService(states);
        assertThrows(IllegalArgumentException.class, () -> s.delta(ta, missing));
        assertThrows(IllegalArgumentException.class, () -> s.delta(ta, tb));
    }

    @Test
    void proposeFlagsCandidateOnlyOverThreshold() {
        StateManager states = Mockito.mock(StateManager.class);
        UUID ta = UUID.randomUUID(), tb = UUID.randomUUID();
        Mockito.when(states.getState(ta)).thenReturn(completed(0.6, 0.1, 500.0));
        Mockito.when(states.getState(tb)).thenReturn(completed(0.2, 0.4, 900.0));
        var s = new TriageService(states);
        // |dNDVI| = 0.4 >= 0.15 -> candidate, but never an event itself.
        var hit = s.propose(ta, tb, 0.15, 0.15);
        assertEquals(true, hit.get("candidate"));
        assertNotNull(hit.get("suggestedTitle"));
        // Thresholds above both deltas -> explicit non-candidate with reason.
        var miss = s.propose(ta, tb, 0.9, 0.9);
        assertEquals(false, miss.get("candidate"));
        assertNotNull(miss.get("reason"));
        assertThrows(IllegalArgumentException.class, () -> s.propose(ta, tb, 0, 0.1));
    }
}
