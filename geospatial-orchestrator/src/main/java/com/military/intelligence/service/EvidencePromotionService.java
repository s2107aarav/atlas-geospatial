package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.EvidencePromotion;
import com.military.intelligence.repository.EvidencePromotionRepository;
import com.military.intelligence.repository.EvidenceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.UUID;

/**
 * The only path UNVERIFIED → REAL: a signed human action with justification.
 * SYNTHETIC can never be promoted — it must be re-collected as real.
 */
@Service
public class EvidencePromotionService {

    private final EvidenceRepository evidence;
    private final EvidencePromotionRepository promotions;

    public EvidencePromotionService(EvidenceRepository evidence,
                                    EvidencePromotionRepository promotions) {
        this.evidence = evidence;
        this.promotions = promotions;
    }

    @Transactional
    public EvidencePromotion promote(UUID evidenceId, String reviewer, String justification) {
        if (reviewer == null || reviewer.isBlank()) {
            throw new IllegalArgumentException("reviewer is required");
        }
        if (justification == null || justification.trim().length() < 10) {
            throw new IllegalArgumentException("justification must be >= 10 chars");
        }
        Evidence e = evidence.findById(evidenceId)
                .orElseThrow(() -> new IllegalArgumentException("evidence not found"));
        if (Boolean.TRUE.equals(e.getSynthetic()) || "SYNTHETIC".equals(e.getProvenanceClass())) {
            throw new IllegalStateException("synthetic evidence cannot be promoted; re-collect as real");
        }
        if ("REAL".equals(e.getProvenanceClass())) {
            // Idempotent: ensure audit row exists, then return it.
            return promotions.findById(evidenceId).orElseGet(() -> savePromotion(e, reviewer, justification));
        }
        if (e.getSha256() == null || e.getSha256().isBlank()) {
            throw new IllegalStateException("missing source hash");
        }
        if (e.getTransformChain() == null || e.getTransformChain().isBlank()) {
            throw new IllegalStateException("missing transform chain");
        }
        EvidencePromotion promotion = savePromotion(e, reviewer, justification);
        // The database requires the append-only promotion event to exist before
        // permitting the materialized tier projection to change.
        e.setProvenanceClass("REAL");
        e.setSynthetic(false);
        evidence.save(e);
        return promotion;
    }

    private EvidencePromotion savePromotion(Evidence e, String reviewer, String justification) {
        EvidencePromotion p = new EvidencePromotion();
        p.setEvidenceId(e.getId());
        p.setReviewer(reviewer.trim());
        p.setJustification(justification.trim());
        p.setPromotedAt(new Timestamp(System.currentTimeMillis()));
        return promotions.saveAndFlush(p);
    }
}
