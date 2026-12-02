package com.military.intelligence.service;

import java.util.List;
import java.util.Map;

/**
 * Item 5 seam for a generative model. The deterministic CopilotService is the
 * default path and needs no model at all. An HTTP model is used ONLY when the
 * LLM_ENDPOINT environment variable is set, and everything it returns is
 * re-validated statement-by-statement before storage. No endpoint configured
 * means no generative calls, ever — the product makes no fake-AI claims.
 */
public interface LlmProvider {

    /** True only when a real endpoint is configured. */
    boolean isConfigured();

    /**
     * Draft assessment prose from investigation JSON. Must return a list of
     * {tag, text, evidenceIds[], modelRef?}; each entry is validated and any
     * non-conforming entry aborts the whole call.
     */
    List<Map<String, Object>> draftFromInvestigation(Map<String, Object> investigationJson);
}
