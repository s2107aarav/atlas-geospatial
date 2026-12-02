package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "assessment_claim")
public class AssessmentClaim {
    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String text;

    @Column(name = "evidence_ids", columnDefinition = "uuid[]")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.ARRAY)
    private UUID[] evidenceIdsArray;

    @Transient
    private List<UUID> evidenceIds;

    @Column(name = "nli_score")
    private Float nliScore;

    @Column(nullable = false, length = 16)
    private String status = "UNVERIFIED";

    @Column(name = "created_at")
    private Timestamp createdAt;

    public AssessmentClaim() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getText() { return text; }
    public void setText(String v) { this.text = v; }
    public UUID[] getEvidenceIdsArray() { return evidenceIdsArray; }
    public void setEvidenceIdsArray(UUID[] v) { this.evidenceIdsArray = v; }
    public List<UUID> getEvidenceIds() {
        if (evidenceIds != null) return evidenceIds;
        return evidenceIdsArray == null ? List.of() : List.of(evidenceIdsArray);
    }
    public void setEvidenceIds(List<UUID> v) {
        this.evidenceIds = v;
        this.evidenceIdsArray = v == null ? new UUID[0] : v.toArray(UUID[]::new);
    }
    public Float getNliScore() { return nliScore; }
    public void setNliScore(Float v) { this.nliScore = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
