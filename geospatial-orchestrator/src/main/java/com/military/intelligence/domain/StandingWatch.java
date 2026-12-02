package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;
import java.util.UUID;

@Entity
@Table(name = "standing_watches")
public class StandingWatch {
    @Id
    private UUID id;
    private Timestamp createdAt;
    private String name;
    private Double minLat;
    private Double maxLat;
    private Double minLon;
    private Double maxLon;
    private Float changeThreshold = 0.3f;
    private Float firmsRadiusKm = 5.0f;
    private Boolean active = true;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Timestamp getCreatedAt() { return createdAt; }
    public void setCreatedAt(Timestamp t) { this.createdAt = t; }
    public String getName() { return name; }
    public void setName(String n) { this.name = n; }
    public Double getMinLat() { return minLat; }
    public void setMinLat(Double v) { this.minLat = v; }
    public Double getMaxLat() { return maxLat; }
    public void setMaxLat(Double v) { this.maxLat = v; }
    public Double getMinLon() { return minLon; }
    public void setMinLon(Double v) { this.minLon = v; }
    public Double getMaxLon() { return maxLon; }
    public void setMaxLon(Double v) { this.maxLon = v; }
    public Float getChangeThreshold() { return changeThreshold; }
    public void setChangeThreshold(Float v) { this.changeThreshold = v; }
    public Float getFirmsRadiusKm() { return firmsRadiusKm; }
    public void setFirmsRadiusKm(Float v) { this.firmsRadiusKm = v; }
    public Boolean getActive() { return active; }
    public void setActive(Boolean v) { this.active = v; }
}
