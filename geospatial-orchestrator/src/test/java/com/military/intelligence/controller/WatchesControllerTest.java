package com.military.intelligence.controller;

import com.military.intelligence.domain.StandingWatch;
import com.military.intelligence.repository.StandingWatchRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class WatchesControllerTest {

    private WatchesController ctrl() {
        StandingWatchRepository repo = Mockito.mock(StandingWatchRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        return new WatchesController(repo);
    }

    private StandingWatch watch() {
        StandingWatch w = new StandingWatch();
        w.setMinLat(10.0); w.setMaxLat(11.0); w.setMinLon(10.0); w.setMaxLon(11.0);
        return w;
    }

    @Test
    void nanThresholdRejected() {
        StandingWatch w = watch();
        w.setChangeThreshold(Float.NaN);
        assertEquals(400, ctrl().create(w).getStatusCode().value());
    }

    @Test
    void outOfRangeThresholdRejected() {
        StandingWatch w = watch();
        w.setChangeThreshold(5.0f);
        assertEquals(400, ctrl().create(w).getStatusCode().value());
    }

    @Test
    void negativeRadiusRejected() {
        StandingWatch w = watch();
        w.setFirmsRadiusKm(-1.0f);
        assertEquals(400, ctrl().create(w).getStatusCode().value());
    }

    @Test
    void validWatchAccepted() {
        ResponseEntity<?> r = ctrl().create(watch());
        assertEquals(200, r.getStatusCode().value());
    }
}
