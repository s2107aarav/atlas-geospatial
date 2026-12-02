package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "planned_action")
public class PlannedAction {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 32)
    private String kind;

    @Column(columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String params;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String rationale;

    @Column(name = "expected_gain", nullable = false)
    private Float expectedGain = 0f;

    @Column(name = "hypothesis_ids", columnDefinition = "uuid[]")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.ARRAY)
    private UUID[] hypothesisIds;

    @Column(name = "gap_id")
    private UUID gapId;

    @Column(nullable = false, length = 16)
    private String status = "PROPOSED";

    @Column(name = "decided_by", length = 256)
    private String decidedBy;

    @Column(name = "decided_at")
    private Timestamp decidedAt;

    @Column(name = "result_evidence_ids", columnDefinition = "uuid[]")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.ARRAY)
    private UUID[] resultEvidenceIds;

    @Column(columnDefinition = "TEXT")
    private String error;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public PlannedAction() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getKind() { return kind; }
    public void setKind(String v) { this.kind = v; }
    public String getParams() { return params; }
    public void setParams(String v) { this.params = v; }
    public String getRationale() { return rationale; }
    public void setRationale(String v) { this.rationale = v; }
    public Float getExpectedGain() { return expectedGain; }
    public void setExpectedGain(Float v) { this.expectedGain = v; }
    public UUID[] getHypothesisIds() { return hypothesisIds; }
    public void setHypothesisIds(UUID[] v) { this.hypothesisIds = v; }
    public UUID getGapId() { return gapId; }
    public void setGapId(UUID v) { this.gapId = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String v) { this.decidedBy = v; }
    public Timestamp getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Timestamp v) { this.decidedAt = v; }
    public UUID[] getResultEvidenceIds() { return resultEvidenceIds; }
    public void setResultEvidenceIds(UUID[] v) { this.resultEvidenceIds = v; }
    public String getError() { return error; }
    public void setError(String v) { this.error = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
