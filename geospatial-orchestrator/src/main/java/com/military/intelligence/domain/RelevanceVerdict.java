package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "relevance_verdict")
public class RelevanceVerdict {

    @Id
    private UUID id;

    @Column(name = "query_fingerprint", nullable = false, length = 64)
    private String queryFingerprint;

    @Column(name = "result_filename", nullable = false, length = 255)
    private String resultFilename;

    @Column(name = "score_at_verdict", nullable = false)
    private Float scoreAtVerdict;

    @Column(nullable = false)
    private Boolean relevant;

    @Column(length = 128)
    private String analyst;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public RelevanceVerdict() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public String getQueryFingerprint() { return queryFingerprint; }
    public void setQueryFingerprint(String v) { this.queryFingerprint = v; }
    public String getResultFilename() { return resultFilename; }
    public void setResultFilename(String v) { this.resultFilename = v; }
    public Float getScoreAtVerdict() { return scoreAtVerdict; }
    public void setScoreAtVerdict(Float v) { this.scoreAtVerdict = v; }
    public Boolean getRelevant() { return relevant; }
    public void setRelevant(Boolean v) { this.relevant = v; }
    public String getAnalyst() { return analyst; }
    public void setAnalyst(String v) { this.analyst = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
