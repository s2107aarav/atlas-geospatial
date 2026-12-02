package com.military.intelligence.service;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** Default: no generative model. Deterministic copilot path only. */
@Service
@org.springframework.context.annotation.Primary
public class NoOpLlmProvider implements LlmProvider {

    private final HttpLlmProvider http;

    public NoOpLlmProvider(HttpLlmProvider http) {
        this.http = http;
    }

    @Override
    public boolean isConfigured() {
        return http.isConfigured();
    }

    @Override
    public List<Map<String, Object>> draftFromInvestigation(Map<String, Object> investigationJson) {
        if (!http.isConfigured()) {
            throw new IllegalStateException(
                    "No generative model configured (set LLM_ENDPOINT); deterministic draft only");
        }
        return http.draftFromInvestigation(investigationJson);
    }
}
