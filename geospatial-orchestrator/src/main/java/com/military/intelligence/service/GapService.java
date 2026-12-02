package com.military.intelligence.service;

import com.military.intelligence.domain.CollectionGap;
import com.military.intelligence.repository.CollectionGapRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Collection gaps are first-class: analyst-authored unknowns plus system
 * suggestions derived from real coverage holes (unlinked events, unverifiable
 * evidence). Suggestions are candidates, never conclusions, and carry no
 * confidence numbers.
 */
@Service
public class GapService {

    private final CollectionGapRepository gaps;

    @PersistenceContext
    private EntityManager entityManager;

    public GapService(CollectionGapRepository gaps) {
        this.gaps = gaps;
    }

    public CollectionGap create(UUID investigationId, String description, String neededType,
                                String neededTimeframe, String neededLocation) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Gap description is required");
        }
        CollectionGap g = new CollectionGap();
        g.setId(UUID.randomUUID());
        g.setInvestigationId(investigationId);
        g.setDescription(description.trim());
        g.setNeededType(neededType);
        g.setNeededTimeframe(neededTimeframe);
        g.setNeededLocation(neededLocation);
        g.setStatus("OPEN");
        g.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return gaps.save(g);
    }

    public CollectionGap address(UUID gapId) {
        CollectionGap g = gaps.findById(gapId)
                .orElseThrow(() -> new IllegalArgumentException("gap not found"));
        g.setStatus("ADDRESSED");
        return gaps.save(g);
    }

    public List<CollectionGap> list(UUID investigationId) {
        return gaps.findByInvestigationId(investigationId);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> suggest(UUID investigationId) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object[]> unlinked = entityManager.createNativeQuery(
                "SELECT id, title FROM event WHERE investigation_id = :iid AND id NOT IN "
                + "(SELECT event_id FROM event_evidence)")
                .setParameter("iid", investigationId)
                .getResultList();
        for (Object[] r : unlinked) {
            Map<String, Object> s = new HashMap<>();
            s.put("kind", "EVENT_COVERAGE");
            s.put("description", "Event has no linked evidence: " + r[1]);
            s.put("eventId", r[0]);
            out.add(s);
        }
        List<Object[]> unverifiable = entityManager.createNativeQuery(
                "SELECT id, source_type FROM evidence WHERE investigation_id = :iid AND synthetic = FALSE "
                + "AND (sha256 IS NULL OR transform_chain IS NULL) LIMIT 20")
                .setParameter("iid", investigationId)
                .getResultList();
        for (Object[] r : unverifiable) {
            Map<String, Object> s = new HashMap<>();
            s.put("kind", "VERIFIABILITY");
            s.put("description", "Evidence lacks hash or transform chain: " + r[1] + " " + r[0]);
            s.put("evidenceId", r[0]);
            out.add(s);
        }
        return out;
    }
}
