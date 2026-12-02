package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "transform_step")
public class TransformStep {

    @Id
    private UUID id;

    @Column(name = "task_id")
    private UUID taskId;

    @Column(name = "investigation_id")
    private UUID investigationId;

    @Column(nullable = false, length = 64)
    private String step;

    @Column(length = 256)
    private String tool;

    @Column(columnDefinition = "TEXT")
    private String params;

    @Column(name = "input_hash", length = 64)
    private String inputHash;

    @Column(name = "output_hash", length = 64)
    private String outputHash;

    @Column(name = "created_at")
    private Timestamp createdAt;

    public TransformStep() {}

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTaskId() { return taskId; }
    public void setTaskId(UUID v) { this.taskId = v; }
    public UUID getInvestigationId() { return investigationId; }
    public void setInvestigationId(UUID v) { this.investigationId = v; }
    public String getStep() { return step; }
    public void setStep(String v) { this.step = v; }
    public String getTool() { return tool; }
    public void setTool(String v) { this.tool = v; }
    public String getParams() { return params; }
    public void setParams(String v) { this.params = v; }
    public String getInputHash() { return inputHash; }
    public void setInputHash(String v) { this.inputHash = v; }
    public String getOutputHash() { return outputHash; }
    public void setOutputHash(String v) { this.outputHash = v; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp v) { this.createdAt = v; }
}
