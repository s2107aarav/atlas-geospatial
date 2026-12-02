package com.military.intelligence.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "tactical_terrain")
public class TacticalTerrain {

    @Id
    private UUID id;

    private String filename;
    private double latitude;
    private double longitude;
    private String terrainClass;
    private float ndvi;
    private float ndwi;
    private float brightness;

    @Column(name = "target_polygon", columnDefinition = "TEXT")
    private String targetPolygon;

    @Column(name = "embedding_model")
    private String embeddingModel;

    @Column(name = "embedding_version")
    private String embeddingVersion;

    @Column(name = "model_revision")
    private String modelRevision;

    @Column(name = "embedding_dimension")
    private Integer embeddingDimension;

    @Column(name = "band_configuration")
    private String bandConfiguration;

    @Column(name = "ingested_at")
    private Timestamp ingestedAt;

    @Column(name = "remoteclip_model")
    private String remoteclipModel;

    @Column(name = "remoteclip_revision")
    private String remoteclipRevision;

    @Column(name = "remoteclip_preprocessing")
    private String remoteclipPreprocessing;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getFilename() { return filename; }
    public void setFilename(String filename) { this.filename = filename; }

    public double getLatitude() { return latitude; }
    public void setLatitude(double latitude) { this.latitude = latitude; }

    public double getLongitude() { return longitude; }
    public void setLongitude(double longitude) { this.longitude = longitude; }

    public String getTerrainClass() { return terrainClass; }
    public void setTerrainClass(String terrainClass) { this.terrainClass = terrainClass; }

    public float getNdvi() { return ndvi; }
    public void setNdvi(float ndvi) { this.ndvi = ndvi; }

    public float getNdwi() { return ndwi; }
    public void setNdwi(float ndwi) { this.ndwi = ndwi; }

    public float getBrightness() { return brightness; }
    public void setBrightness(float brightness) { this.brightness = brightness; }

    public String getTargetPolygon() { return targetPolygon; }
    public void setTargetPolygon(String targetPolygon) { this.targetPolygon = targetPolygon; }

    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }

    public String getEmbeddingVersion() { return embeddingVersion; }
    public void setEmbeddingVersion(String embeddingVersion) { this.embeddingVersion = embeddingVersion; }

    public String getModelRevision() { return modelRevision; }
    public void setModelRevision(String modelRevision) { this.modelRevision = modelRevision; }

    public Integer getEmbeddingDimension() { return embeddingDimension; }
    public void setEmbeddingDimension(Integer embeddingDimension) { this.embeddingDimension = embeddingDimension; }

    public String getBandConfiguration() { return bandConfiguration; }
    public void setBandConfiguration(String bandConfiguration) { this.bandConfiguration = bandConfiguration; }

    public Timestamp getIngestedAt() { return ingestedAt; }
    public void setIngestedAt(Timestamp ingestedAt) { this.ingestedAt = ingestedAt; }

    public String getRemoteclipModel() { return remoteclipModel; }
    public void setRemoteclipModel(String v) { this.remoteclipModel = v; }

    public String getRemoteclipRevision() { return remoteclipRevision; }
    public void setRemoteclipRevision(String v) { this.remoteclipRevision = v; }

    public String getRemoteclipPreprocessing() { return remoteclipPreprocessing; }
    public void setRemoteclipPreprocessing(String v) { this.remoteclipPreprocessing = v; }
}
