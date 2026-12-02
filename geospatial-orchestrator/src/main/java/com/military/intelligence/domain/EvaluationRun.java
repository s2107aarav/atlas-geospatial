package com.military.intelligence.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "evaluation_runs")
public class EvaluationRun {

    @Id
    private UUID id;

    private Timestamp runDate;
    private String mode;
    private String modelId;
    private String datasetVersion;
    private float top1Accuracy;
    private float top3Accuracy;
    private float top5Accuracy;
    private float mrr;
    private float averageLatencyMs;
    @jakarta.persistence.Column(name = "precision_at_k")
    private Float precisionAtK;
    @jakarta.persistence.Column(name = "recall_at_k")
    private Float recallAtK;
    @jakarta.persistence.Column(name = "ndcg_at_k")
    private Float ndcgAtK;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public Timestamp getRunDate() { return runDate; }
    public void setRunDate(Timestamp runDate) { this.runDate = runDate; }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }

    public String getModelId() { return modelId; }
    public void setModelId(String modelId) { this.modelId = modelId; }

    public String getDatasetVersion() { return datasetVersion; }
    public void setDatasetVersion(String datasetVersion) { this.datasetVersion = datasetVersion; }

    public float getTop1Accuracy() { return top1Accuracy; }
    public void setTop1Accuracy(float top1Accuracy) { this.top1Accuracy = top1Accuracy; }

    public float getTop3Accuracy() { return top3Accuracy; }
    public void setTop3Accuracy(float top3Accuracy) { this.top3Accuracy = top3Accuracy; }

    public float getTop5Accuracy() { return top5Accuracy; }
    public void setTop5Accuracy(float top5Accuracy) { this.top5Accuracy = top5Accuracy; }

    public float getMrr() { return mrr; }
    public void setMrr(float mrr) { this.mrr = mrr; }

    public float getAverageLatencyMs() { return averageLatencyMs; }
    public void setAverageLatencyMs(float averageLatencyMs) { this.averageLatencyMs = averageLatencyMs; }

    public Float getPrecisionAtK() { return precisionAtK; }
    public void setPrecisionAtK(Float precisionAtK) { this.precisionAtK = precisionAtK; }

    public Float getRecallAtK() { return recallAtK; }
    public void setRecallAtK(Float recallAtK) { this.recallAtK = recallAtK; }

    public Float getNdcgAtK() { return ndcgAtK; }
    public void setNdcgAtK(Float ndcgAtK) { this.ndcgAtK = ndcgAtK; }
}
