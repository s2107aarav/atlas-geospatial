package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.sql.Timestamp;

@Entity
@Table(name = "ranker_version")
public class RankerVersion {

    @Id
    private String version;

    @Column(columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String weights;

    @Column(columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String penalties;

    @Column(name = "fitted_on")
    private Timestamp fittedOn;

    @Column(columnDefinition = "TEXT")
    private String note;

    public RankerVersion() {}

    public String getVersion() { return version; }
    public void setVersion(String v) { this.version = v; }
    public String getWeights() { return weights; }
    public void setWeights(String v) { this.weights = v; }
    public String getPenalties() { return penalties; }
    public void setPenalties(String v) { this.penalties = v; }
    public Timestamp getFittedOn() { return fittedOn; }
    public void setFittedOn(Timestamp v) { this.fittedOn = v; }
    public String getNote() { return note; }
    public void setNote(String v) { this.note = v; }
}
