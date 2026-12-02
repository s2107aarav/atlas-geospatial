package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * structured confidence rubric with displayed criteria.
 * The system computes which criteria are met; the analyst chooses the word but
 * cannot exceed maxAllowed without a journaled override (override = analyst
 * note on the hypothesis; this service only reports the ceiling).
 * HIGH requires all five; MODERATE requires no unresolved contradiction plus
 * at least one modality and one origin; else LOW. INSUFFICIENT always allowed.
 */
@Service
public class RubricService {

    @org.springframework.beans.factory.annotation.Autowired
    private RlsService rls;

    @PersistenceContext
    private EntityManager entityManager;

    private long count(String sql, UUID iid) {
        Object v = entityManager.createNativeQuery(sql).setParameter("iid", iid).getSingleResult();
        return ((Number) v).longValue();
    }

    public Map<String, Object> evaluate(UUID iid) {
        long modalities = count(
                "SELECT COUNT(DISTINCT source_type) FROM evidence "
                + "WHERE investigation_id = :iid AND synthetic = FALSE", iid);
        long origins = count(
                "SELECT COUNT(DISTINCT publisher) FROM evidence "
                + "WHERE investigation_id = :iid AND synthetic = FALSE AND publisher IS NOT NULL", iid);
        long contradictions = count(
                "SELECT COUNT(*) FROM hypothesis h WHERE h.investigation_id = :iid AND EXISTS "
                + "(SELECT 1 FROM v_hypothesis_conflicts c WHERE c.hypothesis_id = h.id)", iid);
        long openGaps = count(
                "SELECT COUNT(*) FROM collection_gap WHERE investigation_id = :iid AND status = 'OPEN'", iid);
        long taint = rls.asTraining(() -> count(
                "SELECT COUNT(*) FROM hypothesis_evidence he JOIN evidence e ON e.id = he.evidence_id "
                + "WHERE (e.synthetic = TRUE OR e.provenance_class = 'SYNTHETIC') AND he.hypothesis_id IN "
                + "(SELECT id FROM hypothesis WHERE investigation_id = :iid)", iid));

        List<Map<String, Object>> criteria = new ArrayList<>();
        criteria.add(Map.of("id", "multi_modal", "met", modalities >= 2,
                "detail", modalities + " distinct non-synthetic modalities (need 2)"));
        criteria.add(Map.of("id", "independent_origins", "met", origins >= 2,
                "detail", origins + " distinct publishers (need 2)"));
        criteria.add(Map.of("id", "no_unresolved_contradictions", "met", contradictions == 0,
                "detail", contradictions + " contradicted hypotheses"));
        criteria.add(Map.of("id", "no_open_gaps", "met", openGaps == 0,
                "detail", openGaps + " open gaps"));
        criteria.add(Map.of("id", "no_synthetic_taint", "met", taint == 0,
                "detail", taint + " synthetic-tainted hypothesis links"));

        boolean allMet = modalities >= 2 && origins >= 2 && contradictions == 0 && openGaps == 0 && taint == 0;
        boolean moderateOk = contradictions == 0 && modalities >= 1 && origins >= 1;
        Map<String, Object> out = new HashMap<>();
        out.put("criteria", criteria);
        out.put("maxAllowed", allMet ? "HIGH" : (moderateOk ? "MODERATE" : "LOW"));
        return out;
    }
}
