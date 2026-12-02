package com.military.intelligence.controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TilesControllerTest {

    @Test
    void localhostHttpsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> TilesController.validateCogUrl("https://localhost:8000/x.tif", ""));
        assertThrows(IllegalArgumentException.class,
                () -> TilesController.validateCogUrl("https://169.254.169.254/x.tif", ""));
    }

    @Test
    void s3RequiresAllowlistedBucket() {
        assertThrows(IllegalArgumentException.class,
                () -> TilesController.validateCogUrl("s3://secret-bucket/key.tif", ""));
        TilesController.validateCogUrl("s3://open-bucket/key.tif", "open-bucket, other");
        assertThrows(IllegalArgumentException.class,
                () -> TilesController.validateCogUrl("s3://open-bucket/../evil", "open-bucket"));
    }

    @Test
    void plainHttpRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> TilesController.validateCogUrl("http://example.com/x.tif", ""));
    }
}
