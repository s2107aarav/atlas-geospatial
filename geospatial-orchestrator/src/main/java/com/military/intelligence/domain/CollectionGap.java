package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "collection_gap")
public class CollectionGap {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(name = "needed_type", length = 64)
    private String neededType;

    @Column(name = "needed_timeframe", length = 128)
    private String neededTimeframe;

    @Column(name = "needed_location", length = 256)
    private String neededLocation;

    @Column(nullable = false, length = 16)
    private String status = "OPEN";

    @Column(name = "created_at")
    private Timestamp createdAt;

    public CollectionGap() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public String getNeededType() { return neededType; }
    public void setNeededType(String v) { this.neededType = v; }
    public String getNeededTimeframe() { return neededTimeframe; }
    public void setNeededTimeframe(String v) { this.neededTimeframe = v; }
    public String getNeededLocation() { return neededLocation; }
    public void setNeededLocation(String v) { this.neededLocation = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
