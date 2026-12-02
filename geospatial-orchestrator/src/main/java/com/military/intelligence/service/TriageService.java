package com.military.intelligence.service;

import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.domain.TaskStatus;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * spectral-delta triage between two completed
 * missions. Reports ΔNDVI/ΔNDWI/Δbrightness from stored query telemetry and
 * ALWAYS verdicts INSUFFICIENT_BASELINE — percentile ranking needs a retained
 * per-AOI pair distribution (n stated as 0) and query vectors are not retained.
 * Shipping the shape without the statistic would be theater; shipping the
 * statistic without the baseline would be fiction.
 */
@Service
public class TriageService {

    private final StateManager states;

    public TriageService(StateManager states) {
        this.states = states;
    }

    public Map<String, Object> delta(UUID taskA, UUID taskB) {
        StatePayload a = states.getState(taskA);
        StatePayload b = states.getState(taskB);
        if (a == null || b == null) {
            throw new IllegalArgumentException("Both missions must exist (replayable state required)");
        }
        if (a.getStatus() != TaskStatus.COMPLETED || b.getStatus() != TaskStatus.COMPLETED) {
            throw new IllegalArgumentException("Both missions must be COMPLETED");
        }
        Map<String, Object> qa = a.getQueryStats() == null ? Map.of() : a.getQueryStats();
        Map<String, Object> qb = b.getQueryStats() == null ? Map.of() : b.getQueryStats();
        double dNdvi = num(qb, "queryNdvi") - num(qa, "queryNdvi");
        double dNdwi = num(qb, "queryNdwi") - num(qa, "queryNdwi");
        double dBright = num(qb, "queryBrightness") - num(qa, "queryBrightness");
        Map<String, Object> out = new HashMap<>();
        out.put("taskA", taskA);
        out.put("taskB", taskB);
        out.put("deltaNdvi", dNdvi);
        out.put("deltaNdwi", dNdwi);
        out.put("deltaBrightness", dBright);
        out.put("method", "spectral heuristic on stored query telemetry; no embedding comparison (vectors not retained)");
        out.put("baselinePairs", 0);
        out.put("verdict", "INSUFFICIENT_BASELINE");
        return out;
    }

    private static double num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        if (v instanceof Number n) return n.doubleValue();
        throw new IllegalArgumentException("Mission telemetry lacks " + k + " (pre-spectral-contract run?)");
    }

    /**
     * Change-candidate proposal between two completed missions. Returns a candidate
     * for analyst confirm/reject — never creates the event itself. Thresholds on
     * absolute spectral deltas; the candidate carries the numbers that tripped it.
     */
    public Map<String, Object> propose(UUID taskA, UUID taskB, double ndviThreshold, double ndwiThreshold) {
        if (!(ndviThreshold > 0) || !(ndwiThreshold > 0)) {
            throw new IllegalArgumentException("Thresholds must be positive");
        }
        Map<String, Object> d = delta(taskA, taskB);
        double ndvi = Math.abs((Double) d.get("deltaNdvi"));
        double ndwi = Math.abs((Double) d.get("deltaNdwi"));
        boolean hit = ndvi >= ndviThreshold || ndwi >= ndwiThreshold;
        Map<String, Object> out = new HashMap<>(d);
        out.put("candidate", hit);
        out.put("thresholds", Map.of("ndvi", ndviThreshold, "ndwi", ndwiThreshold));
        out.put("suggestedTitle", hit ? "Spectral change between missions (candidate, unconfirmed)" : null);
        out.put("suggestedTimePrecision", hit ? "month" : null);
        if (!hit) {
            out.put("reason", "Deltas below thresholds — no candidate proposed");
        }
        return out;
    }
}
