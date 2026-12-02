package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Synthetic quarantine + verifiability gate. Synthetic evidence can never attach to
 * real assessments; non-synthetic evidence needs hash + transform chain.
 * The hypothesis_evidence join rule lands with the hypothesis model; this service
 * is the single enforcement point it will call.
 */
@Service
public class EvidenceQuarantineService {

    public record Verdict(boolean allowed, String reason) {
        public static Verdict allow() { return new Verdict(true, "ok"); }
        public static Verdict deny(String reason) { return new Verdict(false, reason); }
    }

    private final EvidenceRepository evidenceRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public EvidenceQuarantineService(EvidenceRepository evidenceRepository) {
        this.evidenceRepository = evidenceRepository;
    }

    public Verdict canAttachToAssessment(UUID evidenceId) {
        Evidence e = evidenceRepository.findById(evidenceId).orElse(null);
        if (e == null) {
            return Verdict.deny("evidence not found");
        }
        return canAttach(e);
    }

    public Verdict canAttach(Evidence e) {
        // Tier gate (018): only REAL attaches to real assessments. SYNTHETIC and
        // UNVERIFIED are denied here; legacy boolean kept as defence-in-depth.
        String tier = e.getProvenanceClass();
        if ("SYNTHETIC".equals(tier) || Boolean.TRUE.equals(e.getSynthetic())) {
            return Verdict.deny("synthetic evidence cannot attach to a real assessment");
        }
        if (!"REAL".equals(tier)) {
            return Verdict.deny("unverified evidence cannot attach until human-signed promotion");
        }
        if (e.getSha256() == null || e.getSha256().isBlank()) {
            return Verdict.deny("missing source hash");
        }
        if (e.getTransformChain() == null || e.getTransformChain().isBlank()) {
            return Verdict.deny("missing transform chain");
        }
        return Verdict.allow();
    }

    @SuppressWarnings("unchecked")
    public List<Object[]> auditViolations() {
        return entityManager.createNativeQuery(
                "SELECT id, investigation_id, source_type, reason FROM v_quarantine_violations LIMIT 500")
                .getResultList();
    }
}
