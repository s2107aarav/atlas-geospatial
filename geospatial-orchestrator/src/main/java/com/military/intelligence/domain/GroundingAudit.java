package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "grounding_audit")
public class GroundingAudit {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 32)
    private String source;

    @Column(nullable = false)
    private Integer statements = 0;

    @Column(nullable = false)
    private Integer cited = 0;

    @Column(nullable = false)
    private Integer refused = 0;

    @Column(nullable = false)
    private Integer invalid = 0;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public GroundingAudit() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getSource() { return source; }
    public void setSource(String v) { this.source = v; }
    public Integer getStatements() { return statements; }
    public void setStatements(Integer v) { this.statements = v; }
    public Integer getCited() { return cited; }
    public void setCited(Integer v) { this.cited = v; }
    public Integer getRefused() { return refused; }
    public void setRefused(Integer v) { this.refused = v; }
    public Integer getInvalid() { return invalid; }
    public void setInvalid(Integer v) { this.invalid = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
