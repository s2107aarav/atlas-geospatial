package com.military.intelligence.service;

import com.military.intelligence.domain.SceneSeries;
import com.military.intelligence.repository.SceneSeriesRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyString;

class DriftServiceTest {

    private SceneSeries row(String tile, float drift) {
        SceneSeries s = new SceneSeries();
        s.setId(UUID.randomUUID());
        s.setTileKey(tile);
        s.setT0(Date.valueOf("2024-01-01"));
        s.setT2(Date.valueOf("2024-06-01"));
        s.setDrift(drift);
        s.setModelRevision("f3a9ea7a1723621b0aeceb4de993093704d712c5");
        return s;
    }

    @Test
    void bands() {
        assertEquals("STABLE", DriftService.band(0.0));
        assertEquals("STABLE", DriftService.band(0.049));
        assertEquals("SHIFT", DriftService.band(0.05));
        assertEquals("SHIFT", DriftService.band(0.2));
        assertEquals("REWORK", DriftService.band(0.21));
        assertEquals("UNKNOWN", DriftService.band(Double.NaN));
    }

    @Test
    @SuppressWarnings("unchecked")
    void topRanksAndCaps() {
        SceneSeriesRepository repo = Mockito.mock(SceneSeriesRepository.class);
        Mockito.when(repo.findByDriftGreaterThanEqualOrderByDriftDesc(anyFloat()))
                .thenReturn(List.of(row("b", 0.5f), row("a", 0.1f)));
        var out = new DriftService(repo).top(0.0f, 1);
        assertEquals(1, out.size());
        assertEquals("b", out.get(0).get("tileKey"));
        assertEquals("REWORK", out.get(0).get("band"));
        assertEquals(DriftService.BANDS_VERSION, out.get(0).get("bandsVersion"));
    }

    @Test
    void nullT1Survives() {
        SceneSeriesRepository repo = Mockito.mock(SceneSeriesRepository.class);
        Mockito.when(repo.findByTileKeyOrderByT2Desc(anyString()))
                .thenReturn(List.of(row("a", 0.02f)));
        var out = new DriftService(repo).forTile("a");
        assertEquals("STABLE", out.get(0).get("band"));
    }
}
