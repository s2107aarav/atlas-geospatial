package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.repository.ResolvedEntityRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Entity resolution with no silent merges. Candidates are graded
 * CONFIRMED / PROBABLE / POSSIBLE / UNRESOLVED with reasons; merging is an
 * explicit analyst action that moves aliases + evidence links and stamps the audit.
 * PERSON kind is rejected at the service boundary (schema has no such kind either).
 */
@Service
public class EntityResolutionService {

    public static final Set<String> ALLOWED_KINDS =
            Set.of("LOCATION", "FACILITY", "VESSEL", "ORGANIZATION");

    public record Grade(String resolution, String reason) {}

    private final ResolvedEntityRepository repository;
    private final JournalService journal;

    @org.springframework.beans.factory.annotation.Autowired
    private com.military.intelligence.repository.EvidenceRepository evidence;

    @PersistenceContext
    private EntityManager entityManager;

    public EntityResolutionService(ResolvedEntityRepository repository) {
        this(repository, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public EntityResolutionService(ResolvedEntityRepository repository, JournalService journal) {
        this.repository = repository;
        this.journal = journal;
    }

    public static String normalize(String s) {
        if (s == null) return "";
        return s.trim().toLowerCase().replaceAll("[^a-z0-9 ]", "").replaceAll("\\s+", " ");
    }

    public void requireAllowedKind(String kind) {
        if (kind == null || !ALLOWED_KINDS.contains(kind.toUpperCase())) {
            throw new IllegalArgumentException(
                    "Entity kind not allowed (PERSON and all other kinds prohibited): " + kind);
        }
    }

    @Transactional
    public ResolvedEntity create(UUID investigationId, String kind, String canonicalName,
                                 Set<String> aliases, UUID evidenceId, String relation) {
        requireAllowedKind(kind);
        if (canonicalName == null || canonicalName.isBlank()) {
            throw new IllegalArgumentException("canonicalName is required");
        }
        if (evidenceId != null) {
            var linked = evidence.findById(evidenceId)
                    .orElseThrow(() -> new IllegalArgumentException("evidence not found"));
            if (!investigationId.equals(linked.getInvestigationId())) {
                throw new IllegalArgumentException("evidence belongs to another investigation");
            }
        }
        ResolvedEntity e = new ResolvedEntity();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setKind(kind.toUpperCase());
        e.setCanonicalName(canonicalName.trim());
        e.setResolution("UNRESOLVED");
        e.setResolutionReason("created, awaiting corroboration");
        if (aliases != null) {
            for (String a : aliases) {
                if (a != null && !a.isBlank() && !a.equalsIgnoreCase(canonicalName)) {
                    e.getAliases().add(a.trim());
                }
            }
        }
        e.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        ResolvedEntity saved = repository.save(e);
        if (evidenceId != null) {
            entityManager.createNativeQuery(
                    "INSERT INTO entity_evidence(entity_id, evidence_id, relation) VALUES (:eid, :vid, :rel) ON CONFLICT DO NOTHING")
                    .setParameter("eid", saved.getId())
                    .setParameter("vid", evidenceId)
                    .setParameter("rel", relation != null ? relation : "MENTIONS")
                    .executeUpdate();
        }
        return saved;
    }

    /** Grade a query string against a stored entity. Pure function, tested. */
    public Grade grade(String query, ResolvedEntity e) {
        String q = normalize(query);
        String canon = normalize(e.getCanonicalName());
        if (!q.isEmpty() && q.equals(canon)) {
            return new Grade("CONFIRMED", "exact normalized-name match");
        }
        for (String a : e.getAliases()) {
            if (!q.isEmpty() && q.equals(normalize(a))) {
                return new Grade("CONFIRMED", "exact alias match: " + a);
            }
        }
        if (!q.isEmpty() && (!canon.isEmpty() && (canon.contains(q) || q.contains(canon)))) {
            return new Grade("POSSIBLE", "substring match, needs corroboration");
        }
        return new Grade("UNRESOLVED", "no name or alias match");
    }

    @Transactional
    public ResolvedEntity merge(UUID keepId, UUID dropId, String analyst, String reason) {
        if (keepId.equals(dropId)) {
            throw new IllegalArgumentException("Cannot merge an entity into itself");
        }
        ResolvedEntity keep = repository.findById(keepId)
                .orElseThrow(() -> new IllegalArgumentException("keep entity not found"));
        ResolvedEntity drop = repository.findById(dropId)
                .orElseThrow(() -> new IllegalArgumentException("drop entity not found"));
        if (!java.util.Objects.equals(keep.getInvestigationId(), drop.getInvestigationId())) {
            throw new IllegalArgumentException("entities belong to different investigations");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Merge requires an analyst reason");
        }
        keep.getAliases().add(drop.getCanonicalName());
        keep.getAliases().addAll(drop.getAliases());
        keep.setResolution("CONFIRMED");
        keep.setResolutionReason("analyst merge by " + analyst + ": " + reason);
        repository.save(keep);
        entityManager.createNativeQuery(
                "INSERT INTO entity_evidence(entity_id, evidence_id, relation, analyst) "
                + "SELECT :keep, evidence_id, relation, :analyst FROM entity_evidence WHERE entity_id = :drop "
                + "ON CONFLICT DO NOTHING")
                .setParameter("keep", keepId).setParameter("drop", dropId)
                .setParameter("analyst", analyst).executeUpdate();
        drop.setMergedInto(keepId);
        drop.setResolution("CONFIRMED");
        drop.setResolutionReason("merged into " + keepId + " by " + analyst + ": " + reason);
        repository.save(drop);
        // Cross-kind merges are allowed (reclassification is real analysis) but the
        // kinds travel in the journal so reviewers see exactly what was folded.
        if (journal != null) {
            journal.appendQuiet(keep.getInvestigationId(), analyst, "ENTITY_MERGE",
                    drop.getKind() + " " + dropId + " <- " + keep.getKind() + " " + keepId
                    + " :: " + reason);
        }
        return keep;
    }

    public List<ResolvedEntity> list(UUID investigationId) {
        return repository.findByInvestigationId(investigationId);
    }
}
