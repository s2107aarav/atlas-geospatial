package com.military.intelligence.domain;

/** Every sentence in assessments and LLM output carries one of these. */
public enum StatementTag {
    SOURCE_FACT,
    MODEL_INFERENCE,
    ANALYST_ASSESSMENT,
    INSUFFICIENT_EVIDENCE
}
