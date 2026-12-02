package com.military.intelligence.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public class VectorResponsePayload {
    private UUID taskId;
    private List<Float> vector;
    private float ndvi;
    private float ndwi;
    private float brightness;
    private List<Double> spectralSignature;
    private Long dispatchedAt;
    private Long embeddingCompletedAt;
    private Boolean hasHeatmap;
    private String modelId;
    private String modelVersion;
    private Boolean isPretrained;
    private Integer embeddingDim;

    public UUID getTaskId() { return taskId; }
    public void setTaskId(UUID taskId) { this.taskId = taskId; }

    public List<Float> getVector() { return vector; }
    public void setVector(List<Float> vector) { this.vector = vector; }

    public float getNdvi() { return ndvi; }
    public void setNdvi(float ndvi) { this.ndvi = ndvi; }

    public float getNdwi() { return ndwi; }
    public void setNdwi(float ndwi) { this.ndwi = ndwi; }

    public float getBrightness() { return brightness; }
    public void setBrightness(float brightness) { this.brightness = brightness; }

    public List<Double> getSpectralSignature() { return spectralSignature; }
    public void setSpectralSignature(List<Double> spectralSignature) { this.spectralSignature = spectralSignature; }

    public Long getDispatchedAt() { return dispatchedAt; }
    public void setDispatchedAt(Long dispatchedAt) { this.dispatchedAt = dispatchedAt; }

    public Long getEmbeddingCompletedAt() { return embeddingCompletedAt; }
    public void setEmbeddingCompletedAt(Long embeddingCompletedAt) { this.embeddingCompletedAt = embeddingCompletedAt; }

    public Boolean getHasHeatmap() { return hasHeatmap; }
    public void setHasHeatmap(Boolean hasHeatmap) { this.hasHeatmap = hasHeatmap; }

    public String getModelId() { return modelId; }
    public void setModelId(String modelId) { this.modelId = modelId; }

    public String getModelVersion() { return modelVersion; }
    public void setModelVersion(String modelVersion) { this.modelVersion = modelVersion; }

    public Boolean getIsPretrained() { return isPretrained; }
    public void setIsPretrained(Boolean isPretrained) { this.isPretrained = isPretrained; }

    public Integer getEmbeddingDim() { return embeddingDim; }
    public void setEmbeddingDim(Integer embeddingDim) { this.embeddingDim = embeddingDim; }

    private String modelClass;
    private String modelRevision;
    private String bandConfiguration;

    public String getModelClass() { return modelClass; }
    public void setModelClass(String modelClass) { this.modelClass = modelClass; }

    public String getModelRevision() { return modelRevision; }
    public void setModelRevision(String modelRevision) { this.modelRevision = modelRevision; }

    public String getBandConfiguration() { return bandConfiguration; }
    public void setBandConfiguration(String bandConfiguration) { this.bandConfiguration = bandConfiguration; }

    private String pooling;
    private String normalization;
    private String device;

    public String getPooling() { return pooling; }
    public void setPooling(String pooling) { this.pooling = pooling; }

    public String getNormalization() { return normalization; }
    public void setNormalization(String normalization) { this.normalization = normalization; }

    public String getDevice() { return device; }
    public void setDevice(String device) { this.device = device; }
}
