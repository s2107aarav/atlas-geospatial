package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "evidence_promotion")
public class EvidencePromotion {
    @Id
    @Column(name = "evidence_id")
    private UUID evidenceId;

    @Column(nullable = false, length = 256)
    private String reviewer;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String justification;

    @Column(name = "promoted_at")
    private Timestamp promotedAt;

    @Column(name = "previous_class", length = 16)
    private String previousClass;

    @Column(name = "new_class", length = 16)
    private String newClass;

    @Column(name = "event_hash", length = 64)
    private String eventHash;

    public EvidencePromotion() {}

    public UUID getEvidenceId() { return evidenceId; }
    public void setEvidenceId(UUID v) { this.evidenceId = v; }
    public String getReviewer() { return reviewer; }
    public void setReviewer(String v) { this.reviewer = v; }
    public String getJustification() { return justification; }
    public void setJustification(String v) { this.justification = v; }
    public Timestamp getPromotedAt() { return promotedAt; }
    public void setPromotedAt(Timestamp v) { this.promotedAt = v; }
    public String getPreviousClass() { return previousClass; }
    public void setPreviousClass(String v) { this.previousClass = v; }
    public String getNewClass() { return newClass; }
    public void setNewClass(String v) { this.newClass = v; }
    public String getEventHash() { return eventHash; }
    public void setEventHash(String v) { this.eventHash = v; }
}
