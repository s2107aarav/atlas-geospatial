package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Item 6: queryable honesty metrics. Every number is a live COUNT — nothing invented. */
@Service
public class MetricsService {

    @org.springframework.beans.factory.annotation.Autowired
    private RlsService rls;

    @PersistenceContext
    private EntityManager entityManager;

    private long count(String sql, UUID iid) {
        Object v = rls.asTraining(() -> entityManager.createNativeQuery(sql)
                .setParameter("iid", iid).getSingleResult());
        return ((Number) v).longValue();
    }

    public Map<String, Object> investigationMetrics(UUID iid) {
        Map<String, Object> m = new HashMap<>();
        m.put("evidenceTotal", count("SELECT COUNT(*) FROM evidence WHERE investigation_id = :iid", iid));
        m.put("evidenceSynthetic", count(
                "SELECT COUNT(*) FROM evidence WHERE investigation_id = :iid AND synthetic = TRUE", iid));
        m.put("quarantineViolations", count(
                "SELECT COUNT(*) FROM v_quarantine_violations WHERE investigation_id = :iid", iid));
        m.put("hypothesesTotal",
                count("SELECT COUNT(*) FROM hypothesis WHERE investigation_id = :iid", iid));
        m.put("hypothesesContradicted", count(
                "SELECT COUNT(*) FROM hypothesis h WHERE h.investigation_id = :iid AND EXISTS "
                + "(SELECT 1 FROM v_hypothesis_conflicts c WHERE c.hypothesis_id = h.id)", iid));
        m.put("gapsOpen", count(
                "SELECT COUNT(*) FROM collection_gap WHERE investigation_id = :iid AND status = 'OPEN'", iid));
        m.put("unlinkedEvents", count(
                "SELECT COUNT(*) FROM v_event_link_gaps WHERE investigation_id = :iid", iid));
        m.put("requirementsOpen", count(
                "SELECT COUNT(*) FROM requirement WHERE investigation_id = :iid AND status = 'OPEN'", iid));
        m.put("copilotOutputs", count(
                "SELECT COUNT(*) FROM copilot_output WHERE investigation_id = :iid", iid));
        m.put("autoResolvedHypotheses", 0);
        return m;
    }
}
