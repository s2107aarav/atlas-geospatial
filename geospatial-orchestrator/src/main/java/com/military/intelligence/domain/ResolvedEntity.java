package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Maps table "entity". No PERSON kind exists — enforced by CHECK + service allowlist. */
@Entity
@Table(name = "entity")
public class ResolvedEntity {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 32)
    private String kind;

    @Column(name = "canonical_name", nullable = false, length = 256)
    private String canonicalName;

    @Column(nullable = false, length = 16)
    private String resolution = "UNRESOLVED";

    @Column(name = "resolution_reason", columnDefinition = "TEXT")
    private String resolutionReason;

    @Column(name = "merged_into")
    private UUID mergedInto;

    @ElementCollection
    @CollectionTable(name = "entity_alias", joinColumns = @JoinColumn(name = "entity_id"))
    @Column(name = "alias", length = 256)
    private Set<String> aliases = new HashSet<>();

    @Column(name = "created_at")
    private Timestamp createdAt;

    public ResolvedEntity() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getKind() { return kind; }
    public void setKind(String v) { this.kind = v; }
    public String getCanonicalName() { return canonicalName; }
    public void setCanonicalName(String v) { this.canonicalName = v; }
    public String getResolution() { return resolution; }
    public void setResolution(String v) { this.resolution = v; }
    public String getResolutionReason() { return resolutionReason; }
    public void setResolutionReason(String v) { this.resolutionReason = v; }
    public UUID getMergedInto() { return mergedInto; }
    public void setMergedInto(UUID v) { this.mergedInto = v; }
    public Set<String> getAliases() { return aliases; }
    public void setAliases(Set<String> v) { this.aliases = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
