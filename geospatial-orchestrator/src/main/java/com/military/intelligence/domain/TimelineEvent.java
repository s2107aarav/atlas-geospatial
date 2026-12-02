package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

/** Maps table "event". time_precision is never silently defaulted by readers;
 *  writers must pass it explicitly (unknown is an honest value). */
@Entity
@Table(name = "event")
public class TimelineEvent {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 256)
    private String title;

    @Column(name = "observed_at")
    private Timestamp observedAt;

    @Column(name = "time_precision", nullable = false, length = 16)
    private String timePrecision = "unknown";

    @Column(name = "analyst_justification", columnDefinition = "TEXT")
    private String analystJustification;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public TimelineEvent() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public Timestamp getObservedAt() { return observedAt; }
    public void setObservedAt(Timestamp v) { this.observedAt = v; }
    public String getTimePrecision() { return timePrecision; }
    public void setTimePrecision(String v) { this.timePrecision = v; }
    public String getAnalystJustification() { return analystJustification; }
    public void setAnalystJustification(String v) { this.analystJustification = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
