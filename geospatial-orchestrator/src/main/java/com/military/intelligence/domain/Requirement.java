package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "requirement")
public class Requirement {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 16)
    private String code;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String question;

    @Column(nullable = false, length = 16)
    private String status = "OPEN";

    @Column(length = 128)
    private String analyst;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public Requirement() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getCode() { return code; }
    public void setCode(String v) { this.code = v; }
    public String getQuestion() { return question; }
    public void setQuestion(String v) { this.question = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public String getAnalyst() { return analyst; }
    public void setAnalyst(String v) { this.analyst = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
