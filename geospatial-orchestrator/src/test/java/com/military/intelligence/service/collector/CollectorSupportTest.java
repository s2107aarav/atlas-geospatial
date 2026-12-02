package com.military.intelligence.service.collector;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CollectorSupportTest {

    @Test
    void redirectToInternalBlocked() {
        URI base = URI.create("https://1.1.1.1/a");
        assertThrows(IllegalArgumentException.class,
                () -> CollectorSupport.resolveRedirect(base, "http://localhost:8080/admin"));
        assertThrows(IllegalArgumentException.class,
                () -> CollectorSupport.resolveRedirect(base, "http://169.254.169.254/latest"));
    }

    @Test
    void relativeRedirectStaysPublic() {
        URI base = URI.create("https://1.1.1.1/a/b");
        URI next = CollectorSupport.resolveRedirect(base, "/c.tif");
        assertEquals("https://1.1.1.1/c.tif", next.toString());
    }

    @Test
    void recheckRejectsLoopback() {
        assertThrows(IllegalArgumentException.class, () ->
                CollectorSupport.publicHttpUri("http://localhost:8080/x"));
        assertThrows(IllegalArgumentException.class, () ->
                CollectorSupport.publicHttpUri("http://169.254.169.254/x"));
    }

    @Test
    void documentCaps() {
        assertThrows(IllegalArgumentException.class, () ->
                new DocumentCollector().collect(null, Map.of("text", "x".repeat(200_001))));
        assertThrows(IllegalArgumentException.class, () ->
                new DocumentCollector().collect(null,
                        Map.of("text", "ok", "publisher", "p".repeat(257))));
    }

    @org.junit.jupiter.api.Test
    void blocksNonGlobalIpv4AndIpv6Ranges() throws Exception {
        for (String ip : java.util.List.of("100.64.0.1", "100.127.255.254", "198.18.0.1", "198.19.255.254", "0.1.2.3", "192.0.2.1", "198.51.100.1", "203.0.113.1", "fc00::1", "2001:db8::1", "2002:7f00:1::")) {
            org.junit.jupiter.api.Assertions.assertFalse(CollectorSupport.isPublic(java.net.InetAddress.getByName(ip)), ip);
        }
        org.junit.jupiter.api.Assertions.assertTrue(CollectorSupport.isPublic(java.net.InetAddress.getByName("8.8.8.8")));
    }

    @org.junit.jupiter.api.Test
    void fetchAbortsAtTheStreamingLimit() {
        var bytesRead = new java.util.concurrent.atomic.AtomicInteger();
        java.io.InputStream endless = new java.io.InputStream() {
            public int read() { bytesRead.incrementAndGet(); return 'a'; }
        };
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> PublicHttpFetch.readBounded(endless, 1024));
        org.junit.jupiter.api.Assertions.assertEquals(1025, bytesRead.get());
    }
}
