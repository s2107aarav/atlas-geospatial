package com.military.intelligence.service;

/** GeoRSCLIP weights are absent on the worker. Callers map this to 503/unavailable. */
public class RemoteClipUnavailableException extends IllegalStateException {
    public RemoteClipUnavailableException(String message) {
        super(message);
    }
}
