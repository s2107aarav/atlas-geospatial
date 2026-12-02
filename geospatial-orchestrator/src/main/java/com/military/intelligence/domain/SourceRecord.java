package com.military.intelligence.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "source_registry")
public class SourceRecord {

    @Id
    private String name;

    private String type;

    @Column(name = "access_method", length = 256)
    private String accessMethod;

    @Column(length = 256)
    private String license;

    @Column(name = "tos_url", columnDefinition = "TEXT")
    private String tosUrl;

    @Column(name = "rate_limit", length = 128)
    private String rateLimit;

    @Column(name = "retention_rule", length = 256)
    private String retentionRule;

    @Column(name = "allowed_uses", columnDefinition = "TEXT")
    private String allowedUses;

    @Column(name = "reliability_note", columnDefinition = "TEXT")
    private String reliabilityNote;

    /** Admiralty-style source grade A..F, NULL = ungraded. Analyst-set only. */
    @Column(length = 1)
    private String reliability;

    @Column(name = "reliability_set_by", length = 256)
    private String reliabilitySetBy;

    @Column(name = "reliability_set_at")
    private java.sql.Timestamp reliabilitySetAt;

    @Column(name = "reliability_reason", columnDefinition = "TEXT")
    private String reliabilityReason;

    public SourceRecord() {}

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getType() { return type; }
    public void setType(String v) { this.type = v; }
    public String getAccessMethod() { return accessMethod; }
    public void setAccessMethod(String v) { this.accessMethod = v; }
    public String getLicense() { return license; }
    public void setLicense(String v) { this.license = v; }
    public String getTosUrl() { return tosUrl; }
    public void setTosUrl(String v) { this.tosUrl = v; }
    public String getRateLimit() { return rateLimit; }
    public void setRateLimit(String v) { this.rateLimit = v; }
    public String getRetentionRule() { return retentionRule; }
    public void setRetentionRule(String v) { this.retentionRule = v; }
    public String getAllowedUses() { return allowedUses; }
    public void setAllowedUses(String v) { this.allowedUses = v; }
    public String getReliabilityNote() { return reliabilityNote; }
    public void setReliabilityNote(String v) { this.reliabilityNote = v; }
    public String getReliability() { return reliability; }
    public void setReliability(String v) { this.reliability = v; }
    public String getReliabilitySetBy() { return reliabilitySetBy; }
    public void setReliabilitySetBy(String v) { this.reliabilitySetBy = v; }
    public java.sql.Timestamp getReliabilitySetAt() { return reliabilitySetAt; }
    public void setReliabilitySetAt(java.sql.Timestamp v) { this.reliabilitySetAt = v; }
    public String getReliabilityReason() { return reliabilityReason; }
    public void setReliabilityReason(String v) { this.reliabilityReason = v; }
}
