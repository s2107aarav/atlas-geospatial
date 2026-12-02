package com.military.intelligence.domain;

public class SearchResult {
    private String filename;
    private double latitude;
    private double longitude;
    private double similarityScore;
    private String terrainClass;
    private float ndvi;
    private float ndwi;
    private float brightness;
    private double vitScore;
    private double ndviScore;
    private double ndwiScore;
    private double brightnessScore;
    private double hybridScore;
    private String explanation;
    private java.util.List<java.util.List<Double>> targetPolygon;
    private String embeddingModel;
    private String modelVersion;
    private String georefQuality;

    /** Jackson deserialization (Redis replay, evidence pack, rerank requests). */
    public SearchResult() {}

    public SearchResult(String filename, double latitude, double longitude, double similarityScore,
                        String terrainClass, float ndvi, float ndwi, float brightness,
                        double vitScore, double ndviScore, double ndwiScore, double brightnessScore,
                        double hybridScore, String explanation) {
        this.filename = filename;
        this.latitude = latitude;
        this.longitude = longitude;
        this.similarityScore = similarityScore;
        this.terrainClass = terrainClass;
        this.ndvi = ndvi;
        this.ndwi = ndwi;
        this.brightness = brightness;
        this.vitScore = vitScore;
        this.ndviScore = ndviScore;
        this.ndwiScore = ndwiScore;
        this.brightnessScore = brightnessScore;
        this.hybridScore = hybridScore;
        this.explanation = explanation;
    }

    public void setTargetPolygon(java.util.List<java.util.List<Double>> targetPolygon) {
        this.targetPolygon = targetPolygon;
    }

    public java.util.List<java.util.List<Double>> getTargetPolygon() {
        return targetPolygon;
    }

    public String getFilename() { return filename; }
    public void setFilename(String filename) { this.filename = filename; }
    public double getLatitude() { return latitude; }
    public void setLatitude(double latitude) { this.latitude = latitude; }
    public double getLongitude() { return longitude; }
    public void setLongitude(double longitude) { this.longitude = longitude; }
    public double getSimilarityScore() { return similarityScore; }
    public void setSimilarityScore(double similarityScore) { this.similarityScore = similarityScore; }
    public String getTerrainClass() { return terrainClass; }
    public void setTerrainClass(String terrainClass) { this.terrainClass = terrainClass; }
    public float getNdvi() { return ndvi; }
    public void setNdvi(float ndvi) { this.ndvi = ndvi; }
    public float getNdwi() { return ndwi; }
    public void setNdwi(float ndwi) { this.ndwi = ndwi; }
    public float getBrightness() { return brightness; }
    public void setBrightness(float brightness) { this.brightness = brightness; }
    public double getVitScore() { return vitScore; }
    public void setVitScore(double vitScore) { this.vitScore = vitScore; }
    public double getNdviScore() { return ndviScore; }
    public void setNdviScore(double ndviScore) { this.ndviScore = ndviScore; }
    public double getNdwiScore() { return ndwiScore; }
    public void setNdwiScore(double ndwiScore) { this.ndwiScore = ndwiScore; }
    public double getBrightnessScore() { return brightnessScore; }
    public void setBrightnessScore(double brightnessScore) { this.brightnessScore = brightnessScore; }
    public double getHybridScore() { return hybridScore; }
    public void setHybridScore(double hybridScore) { this.hybridScore = hybridScore; }
    public String getExplanation() { return explanation; }
    public void setExplanation(String explanation) { this.explanation = explanation; }

    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }

    public String getModelVersion() { return modelVersion; }
    public void setModelVersion(String modelVersion) { this.modelVersion = modelVersion; }

    public String getGeorefQuality() { return georefQuality; }
    public void setGeorefQuality(String georefQuality) { this.georefQuality = georefQuality; }

    /** True when this hit must never render as a map position. */
    public boolean isSyntheticGeo() { return "synthetic".equalsIgnoreCase(georefQuality); }
}
