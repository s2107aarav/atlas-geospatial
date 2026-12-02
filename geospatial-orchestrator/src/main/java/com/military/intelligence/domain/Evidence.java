package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "evidence")
public class Evidence {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(name = "source_type", nullable = false, length = 64)
    private String sourceType;

    @Column(name = "source_uri", columnDefinition = "TEXT")
    private String sourceUri;

    @Column(length = 256)
    private String publisher;

    @Column(name = "collected_at")
    private Timestamp collectedAt;

    @Column(name = "observed_at")
    private Timestamp observedAt;
    @Column(name = "time_precision", nullable = false, length = 16)
    private String timePrecision = "unknown";

    @Column(length = 128)
    private String mime;
    @Column(length = 64)
    private String sha256;

    @Column(name = "ingest_method", nullable = false, length = 64)
    private String ingestMethod;

    @Column(name = "transform_chain", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String transformChain;

    @Column(name = "model_id", length = 256)
    private String modelId;

    @Column(name = "model_revision", length = 64)
    private String modelRevision;

    @Column(nullable = false, length = 32)
    private String strength = "THIRD_PARTY_REPORT";

    @Column(nullable = false)
    private Boolean synthetic = false;

    /** Tiered provenance: REAL | UNVERIFIED | SYNTHETIC. Default UNVERIFIED — an
     * unverified upload must never present as real. Promotion to REAL is a
     * signed human action recorded in evidence_promotion. See 018 migration. */
    @Column(name = "provenance_class", nullable = false, length = 16)
    private String provenanceClass = "UNVERIFIED";

    @Column(name = "prior_hash", length = 64)
    private String priorHash;

    @Column(name = "chain_hash", length = 64)
    private String chainHash;

    @Column(name = "chain_sequence")
    private Long chainSequence;

    @Column(name = "chain_version")
    private Short chainVersion;

    @Column(name = "task_id")
    private UUID taskId;

    @Column(name = "tactical_terrain_id")
    private UUID tacticalTerrainId;

    @Column(name = "analyst_note", columnDefinition = "TEXT")
    private String analystNote;

    /** T1: WHEN the depicted occurrence happened (null = unstated). observed_at stays the OBSERVATION time. */
    @Column(name = "event_time")
    private Timestamp eventTime;

    /** T1: WHEN the source reported/published (null = unstated). */
    @Column(name = "report_time")
    private Timestamp reportTime;

    @Column(name = "temporal_quality", nullable = false, length = 16)
    private String temporalQuality = "unknown";

    @Column(name = "created_at")
    private Timestamp createdAt;

    /** Required by JPA/Jackson; production code sets fields explicitly. */
    public Evidence() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String v) { this.sourceType = v; }
    public String getSourceUri() { return sourceUri; }
    public void setSourceUri(String v) { this.sourceUri = v; }
    public String getPublisher() { return publisher; }
    public void setPublisher(String v) { this.publisher = v; }
    public Timestamp getCollectedAt() { return collectedAt; }
    public void setCollectedAt(Timestamp v) { this.collectedAt = v; }
    public Timestamp getObservedAt() { return observedAt; }
    public void setObservedAt(Timestamp v) { this.observedAt = v; }
    public String getTimePrecision() { return timePrecision; }
    public void setTimePrecision(String v) { this.timePrecision = v; }
    public String getMime() { return mime; }
    public void setMime(String v) { this.mime = v; }
    public String getSha256() { return sha256; }
    public void setSha256(String v) { this.sha256 = v; }
    public String getIngestMethod() { return ingestMethod; }
    public void setIngestMethod(String v) { this.ingestMethod = v; }
    public String getTransformChain() { return transformChain; }
    public void setTransformChain(String v) { this.transformChain = v; }
    public String getModelId() { return modelId; }
    public void setModelId(String v) { this.modelId = v; }
    public String getModelRevision() { return modelRevision; }
    public void setModelRevision(String v) { this.modelRevision = v; }
    public String getStrength() { return strength; }
    public void setStrength(String v) { this.strength = v; }
    public Boolean getSynthetic() { return synthetic; }
    public void setSynthetic(Boolean v) { this.synthetic = v; }
    public String getProvenanceClass() { return provenanceClass; }
    public void setProvenanceClass(String v) { this.provenanceClass = v; }
    public String getPriorHash() { return priorHash; }
    public void setPriorHash(String v) { this.priorHash = v; }
    public String getChainHash() { return chainHash; }
    public void setChainHash(String v) { this.chainHash = v; }
    public Long getChainSequence() { return chainSequence; }
    public void setChainSequence(Long v) { this.chainSequence = v; }
    public Short getChainVersion() { return chainVersion; }
    public void setChainVersion(Short v) { this.chainVersion = v; }
    public UUID getTaskId() { return taskId; }
    public void setTaskId(UUID v) { this.taskId = v; }
    public UUID getTacticalTerrainId() { return tacticalTerrainId; }
    public void setTacticalTerrainId(UUID v) { this.tacticalTerrainId = v; }
    public String getAnalystNote() { return analystNote; }
    public void setAnalystNote(String v) { this.analystNote = v; }
    public Timestamp getEventTime() { return eventTime; }
    public void setEventTime(Timestamp v) { this.eventTime = v; }
    public Timestamp getReportTime() { return reportTime; }
    public void setReportTime(Timestamp v) { this.reportTime = v; }
    public String getTemporalQuality() { return temporalQuality; }
    public void setTemporalQuality(String v) { this.temporalQuality = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
