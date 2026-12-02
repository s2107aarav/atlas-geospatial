package com.military.intelligence.service.collector;

/** Upstream fair-use throttle. Controllers map this to HTTP 429, not failure. */
public class RateLimitedException extends IllegalStateException {
    public RateLimitedException(String message) {
        super(message);
    }
}
