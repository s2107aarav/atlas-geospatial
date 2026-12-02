package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "hypothesis")
public class Hypothesis {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String statement;

    @Column(nullable = false, length = 32)
    private String status = "OPEN";

    @Column(length = 128)
    private String analyst;

    /** ANALYST or AUTO_RED_TEAM. Red-team rows train on SYNTHETIC and can never conclude. */
    @Column(length = 16, nullable = false)
    private String origin = "ANALYST";

    @Column(name = "created_at")
    private Timestamp createdAt;

    public Hypothesis() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getStatement() { return statement; }
    public void setStatement(String v) { this.statement = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public String getAnalyst() { return analyst; }
    public void setAnalyst(String v) { this.analyst = v; }
    public String getOrigin() { return origin; }
    public void setOrigin(String v) { this.origin = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
