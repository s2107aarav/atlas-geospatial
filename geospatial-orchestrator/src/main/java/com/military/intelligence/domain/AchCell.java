package com.military.intelligence.domain;

import jakarta.persistence.*;
import java.io.Serializable;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "ach_cell")
@IdClass(AchCell.AchCellId.class)
public class AchCell {
    @Id
    @Column(name = "hypothesis_id")
    private UUID hypothesisId;

    @Id
    @Column(name = "evidence_id")
    private UUID evidenceId;

    @Column(nullable = false, length = 8)
    private String rating = "N";

    @Column(columnDefinition = "TEXT")
    private String rationale;

    @Column(length = 128)
    private String analyst;

    @Column(name = "rated_at")
    private Timestamp ratedAt;

    public AchCell() {}

    public UUID getHypothesisId() { return hypothesisId; }
    public void setHypothesisId(UUID v) { this.hypothesisId = v; }
    public UUID getEvidenceId() { return evidenceId; }
    public void setEvidenceId(UUID v) { this.evidenceId = v; }
    public String getRating() { return rating; }
    public void setRating(String v) { this.rating = v; }
    public String getRationale() { return rationale; }
    public void setRationale(String v) { this.rationale = v; }
    public String getAnalyst() { return analyst; }
    public void setAnalyst(String v) { this.analyst = v; }
    public Timestamp getRatedAt() { return ratedAt; }
    public void setRatedAt(Timestamp v) { this.ratedAt = v; }

    public static class AchCellId implements Serializable {
        private UUID hypothesisId;
        private UUID evidenceId;

        public AchCellId() {}
        public AchCellId(UUID h, UUID e) { this.hypothesisId = h; this.evidenceId = e; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof AchCellId other)) return false;
            return Objects.equals(hypothesisId, other.hypothesisId)
                && Objects.equals(evidenceId, other.evidenceId);
        }

        @Override
        public int hashCode() { return Objects.hash(hypothesisId, evidenceId); }
    }
}
