package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RemoteClipServiceTest {

    private static List<Double> unitVec(int dim, double first) {
        List<Double> v = new ArrayList<>();
        v.add(first);
        double rest = Math.sqrt(Math.max(0.0, 1.0 - first * first) / (dim - 1));
        for (int i = 1; i < dim; i++) v.add(rest);
        return v;
    }

    private static RemoteClipService stub(Map<String, Object> response, RuntimeException error) {
        return new RemoteClipService(new ObjectMapper()) {
            @Override
            protected Map<String, Object> embedViaHttp(String text) {
                if (error != null) throw error;
                return response;
            }
        };
    }

    private static Map<String, Object> okResponse() {
        Map<String, Object> m = new HashMap<>();
        m.put("isPretrained", true);
        m.put("dim", 512);
        m.put("model", RemoteClipService.MODEL);
        m.put("revision", RemoteClipService.REVISION);
        m.put("vector", unitVec(512, 0.5));
        return m;
    }

    @Test
    void acceptsValidPretrainedVector() throws Exception {
        RemoteClipService svc = stub(okResponse(), null);
        RemoteClipService.ClipVector q = svc.embedText("solar farm near river");
        assertEquals(512, q.vector().size());
        assertEquals(RemoteClipService.MODEL, q.model());
        assertEquals(RemoteClipService.REVISION, q.revision());
    }

    @Test
    void refusesNonPretrained() {
        Map<String, Object> r = okResponse();
        r.put("isPretrained", false);
        assertThrows(IllegalStateException.class, () -> stub(r, null).embedText("solar farm"));
    }

    @Test
    void refusesDimMismatch() {
        Map<String, Object> r = okResponse();
        r.put("dim", 384);
        assertThrows(IllegalStateException.class, () -> stub(r, null).embedText("solar farm"));
    }

    @Test
    void refusesModelMismatch() {
        Map<String, Object> r = okResponse();
        r.put("model", "other/clip");
        assertThrows(IllegalStateException.class, () -> stub(r, null).embedText("solar farm"));
        Map<String, Object> r2 = okResponse();
        r2.put("revision", "deadbeef");
        assertThrows(IllegalStateException.class, () -> stub(r2, null).embedText("solar farm"));
    }

    @Test
    void refusesNonNormalized() {
        Map<String, Object> r = okResponse();
        List<Double> v = new ArrayList<>();
        for (int i = 0; i < 512; i++) v.add(1.0);
        r.put("vector", v);
        assertThrows(IllegalStateException.class, () -> stub(r, null).embedText("solar farm"));
    }

    @Test
    void unavailablePropagates() {
        RemoteClipService svc = stub(null, new RemoteClipUnavailableException("no weights"));
        assertThrows(RemoteClipUnavailableException.class, () -> svc.embedText("solar farm"));
    }

    @Test
    void rejectsBadText() {
        RemoteClipService svc = stub(okResponse(), null);
        assertThrows(IllegalArgumentException.class, () -> svc.embedText("  "));
        assertThrows(IllegalArgumentException.class, () -> svc.embedText(null));
        assertThrows(IllegalArgumentException.class, () -> svc.embedText("x".repeat(513)));
    }

    @Test
    void pinnedIdentity() {
        assertEquals(512, RemoteClipService.DIM);
        assertEquals("Zilun/GeoRSCLIP:RS5M_ViT-B-32", RemoteClipService.MODEL);
        assertEquals("4920188e6eba4e711ef9848cfd7cb77e874ee33f", RemoteClipService.REVISION);
    }
}
