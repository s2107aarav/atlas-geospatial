package com.military.intelligence.service;

import com.military.intelligence.domain.TimelineEvent;
import com.military.intelligence.repository.TimelineEventRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Events require >= 2 linked evidence rows or an explicit analyst justification.
 * time_precision is mandatory input (unknown is honest, null is not).
 */
@Service
public class EventService {

    public static final Set<String> PRECISIONS = Set.of("exact", "day", "week", "month", "unknown");

    private final TimelineEventRepository repository;

    @org.springframework.beans.factory.annotation.Autowired
    private com.military.intelligence.repository.EvidenceRepository evidence;

    @PersistenceContext
    private EntityManager entityManager;

    public EventService(TimelineEventRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public TimelineEvent create(UUID investigationId, String title, Timestamp observedAt,
                                String timePrecision, List<UUID> evidenceIds, String justification) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("Event title is required");
        }
        if (timePrecision == null || !PRECISIONS.contains(timePrecision)) {
            throw new IllegalArgumentException("time_precision is required (unknown is honest, null is not)");
        }
        evidenceIds = evidenceIds == null ? List.of()
                : new java.util.ArrayList<>(new java.util.LinkedHashSet<>(evidenceIds));
        for (UUID vid : evidenceIds) {
            if (vid == null) throw new IllegalArgumentException("evidence id is required");
            var linked = evidence.findById(vid)
                    .orElseThrow(() -> new IllegalArgumentException("evidence not found"));
            if (!investigationId.equals(linked.getInvestigationId())) {
                throw new IllegalArgumentException("evidence belongs to another investigation");
            }
        }
        int links = evidenceIds.size();
        if (links < 2 && (justification == null || justification.isBlank())) {
            throw new IllegalArgumentException(
                    "Event needs >= 2 evidence links or an explicit analyst justification");
        }
        TimelineEvent e = new TimelineEvent();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setTitle(title.trim());
        e.setObservedAt(observedAt);
        e.setTimePrecision(timePrecision);
        e.setAnalystJustification(justification);
        e.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        TimelineEvent saved = repository.save(e);
        if (evidenceIds != null) {
            for (UUID vid : evidenceIds) {
                entityManager.createNativeQuery(
                        "INSERT INTO event_evidence(event_id, evidence_id) VALUES (:eid, :vid) ON CONFLICT DO NOTHING")
                        .setParameter("eid", saved.getId())
                        .setParameter("vid", vid)
                        .executeUpdate();
            }
        }
        return saved;
    }

    public List<TimelineEvent> timeline(UUID investigationId) {
        return repository.findByInvestigationIdOrderByObservedAtAsc(investigationId);
    }
}
