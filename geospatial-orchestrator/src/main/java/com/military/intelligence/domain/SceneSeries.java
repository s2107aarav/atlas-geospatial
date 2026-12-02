package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "scene_series")
public class SceneSeries {

    @Id
    private UUID id;

    @Column(name = "tile_key", nullable = false)
    private String tileKey;

    @Column(name = "t0", nullable = false)
    private java.sql.Date t0;

    @Column(name = "t1")
    private java.sql.Date t1;

    @Column(name = "t2", nullable = false)
    private java.sql.Date t2;

    @Column(name = "scene_ids", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String sceneIds;

    @Column(name = "model_id", nullable = false, length = 256)
    private String modelId;

    @Column(name = "model_revision", length = 64)
    private String modelRevision;

    @Column(nullable = false)
    private Float drift;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public SceneSeries() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public String getTileKey() { return tileKey; }
    public void setTileKey(String v) { this.tileKey = v; }
    public java.sql.Date getT0() { return t0; }
    public void setT0(java.sql.Date v) { this.t0 = v; }
    public java.sql.Date getT1() { return t1; }
    public void setT1(java.sql.Date v) { this.t1 = v; }
    public java.sql.Date getT2() { return t2; }
    public void setT2(java.sql.Date v) { this.t2 = v; }
    public String getSceneIds() { return sceneIds; }
    public void setSceneIds(String v) { this.sceneIds = v; }
    public String getModelId() { return modelId; }
    public void setModelId(String v) { this.modelId = v; }
    public String getModelRevision() { return modelRevision; }
    public void setModelRevision(String v) { this.modelRevision = v; }
    public Float getDrift() { return drift; }
    public void setDrift(Float v) { this.drift = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
