package com.military.intelligence.domain;

/** Evidence-strength vocabulary. Never a bare float without defensible statistics. */
public enum EvidenceStrength {
    DIRECT_OBSERVATION,
    DERIVED_MODEL_OUTPUT,
    THIRD_PARTY_REPORT,
    ANALYST_JUDGMENT
}
