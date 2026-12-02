package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "stac_scene")
public class StacScene {

    @Id
    private UUID id;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 64)
    private String collection = "sentinel-2-l2a";

    @Column(name = "item_id", nullable = false, length = 256)
    private String itemId;

    @Column(name = "acquired_at")
    private Timestamp acquiredAt;

    @Column(name = "time_precision", nullable = false, length = 16)
    private String timePrecision = "exact";

    @Column(columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String bbox;

    @Column(columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String geometry;

    @Column(name = "cloud_cover")
    private Float cloudCover;

    @Column(name = "mgrs_tile", length = 16)
    private String mgrsTile;

    @Column(length = 32)
    private String platform;

    @Column(name = "visual_asset", columnDefinition = "TEXT")
    private String visualAsset;

    @Column(name = "thumbnail_asset", columnDefinition = "TEXT")
    private String thumbnailAsset;

    @Column(name = "product_asset", columnDefinition = "TEXT")
    private String productAsset;

    @Column(name = "self_url", columnDefinition = "TEXT")
    private String selfUrl;

    @Column(name = "tileable", nullable = false)
    private Boolean tileable = false;

    @Column(name = "tileable_reason", columnDefinition = "TEXT")
    private String tileableReason;

    @Column(name = "content_hash", length = 64)
    private String contentHash;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public StacScene() {}

    public UUID getId() { return id; }
    public void setId(UUID v) { this.id = v; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getCollection() { return collection; }
    public void setCollection(String v) { this.collection = v; }
    public String getItemId() { return itemId; }
    public void setItemId(String v) { this.itemId = v; }
    public Timestamp getAcquiredAt() { return acquiredAt; }
    public void setAcquiredAt(Timestamp v) { this.acquiredAt = v; }
    public String getTimePrecision() { return timePrecision; }
    public void setTimePrecision(String v) { this.timePrecision = v; }
    public String getBbox() { return bbox; }
    public void setBbox(String v) { this.bbox = v; }
    public String getGeometry() { return geometry; }
    public void setGeometry(String v) { this.geometry = v; }
    public Float getCloudCover() { return cloudCover; }
    public void setCloudCover(Float v) { this.cloudCover = v; }
    public String getMgrsTile() { return mgrsTile; }
    public void setMgrsTile(String v) { this.mgrsTile = v; }
    public String getPlatform() { return platform; }
    public void setPlatform(String v) { this.platform = v; }
    public String getVisualAsset() { return visualAsset; }
    public void setVisualAsset(String v) { this.visualAsset = v; }
    public String getThumbnailAsset() { return thumbnailAsset; }
    public void setThumbnailAsset(String v) { this.thumbnailAsset = v; }
    public String getProductAsset() { return productAsset; }
    public void setProductAsset(String v) { this.productAsset = v; }
    public String getSelfUrl() { return selfUrl; }
    public void setSelfUrl(String v) { this.selfUrl = v; }
    public Boolean getTileable() { return tileable; }
    public void setTileable(Boolean v) { this.tileable = v; }
    public String getTileableReason() { return tileableReason; }
    public void setTileableReason(String v) { this.tileableReason = v; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String v) { this.contentHash = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
