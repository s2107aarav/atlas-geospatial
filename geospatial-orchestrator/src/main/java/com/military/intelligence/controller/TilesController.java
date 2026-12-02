package com.military.intelligence.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Phase 3: TiTiler proxy with 1h TileJSON cache. No imagery stored in Postgres. */
@RestController
@RequestMapping("/api/v1/intelligence/tiles")
public class TilesController {
    private static final Logger log = LoggerFactory.getLogger(TilesController.class);

    @Value("${titiler.base-url:http://titiler:8000}")
    private String titilerBase;

    @Value("${titiler.s3-allowlist:}")
    private String s3Allowlist = "";

    @Value("${titiler.source-base-url:http://backend:8080}")
    private String sourceBase;
    private final ConcurrentHashMap<String, SourceEntry> sources = new ConcurrentHashMap<>();
    record SourceEntry(URI uri, long at) {}

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(1500))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ConcurrentHashMap<String, CacheEntry> tileJsonCache = new ConcurrentHashMap<>();
    private static final int TILE_CACHE_MAX = 500;

    record CacheEntry(String body, long at) {}

    /** Testable gate: https must be public (no localhost/metadata), s3 only from allowlisted buckets. */
    static void validateCogUrl(String cogUrl, String allowlistCsv) {
        if (cogUrl == null || cogUrl.isBlank() || cogUrl.length() > 2048) {
            throw new IllegalArgumentException("url must be s3:// or https:// COG");
        }
        if (cogUrl.startsWith("s3://")) {
            String rest = cogUrl.substring(5);
            String bucket = rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest;
            boolean allowed = java.util.Arrays.stream(allowlistCsv.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).anyMatch(b -> b.equals(bucket));
            if (!allowed) {
                throw new IllegalArgumentException("s3 bucket not allowlisted");
            }
            if (rest.isBlank() || rest.contains("..")) {
                throw new IllegalArgumentException("invalid s3 key");
            }
            return;
        }
        if (!cogUrl.startsWith("https://")) {
            throw new IllegalArgumentException("url must be s3:// or https:// COG");
        }
        // Reuse the lawful-fetch guard: blocks localhost, metadata IP, loopback, etc.
        com.military.intelligence.service.collector.CollectorSupport.publicHttpUri(cogUrl);
    }

    @GetMapping("/tilejson")
    public ResponseEntity<?> tileJson(@RequestParam("url") String cogUrl) {
        try {
            validateCogUrl(cogUrl, s3Allowlist);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
        String key = cogUrl;
        CacheEntry hit = tileJsonCache.get(key);
        if (hit != null && System.currentTimeMillis() - hit.at() < 3_600_000) {
            return ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON).header("X-Cache", "HIT").body(hit.body());
        }
        try {
            String fetchUrl = cogUrl;
            if (cogUrl.startsWith("https://")) {
                sources.entrySet().removeIf(e -> System.currentTimeMillis() - e.getValue().at() > 3_600_000);
                if (sources.size() >= TILE_CACHE_MAX) return ResponseEntity.status(503).body(Map.of("error", "Tile source limit reached"));
                String token = java.util.UUID.randomUUID().toString();
                sources.put(token, new SourceEntry(URI.create(cogUrl), System.currentTimeMillis()));
                fetchUrl = sourceBase + "/api/v1/intelligence/tiles/source/" + token;
            }
            String target = titilerBase + "/cog/WebMercatorQuad/tilejson.json?url="
                    + java.net.URLEncoder.encode(fetchUrl, java.nio.charset.StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder().uri(URI.create(target))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return ResponseEntity.status(502).body(Map.of("error", "TiTiler unavailable"));
            }
            if (tileJsonCache.size() >= TILE_CACHE_MAX) {
                tileJsonCache.clear();
            }
            tileJsonCache.put(key, new CacheEntry(resp.body(), System.currentTimeMillis()));
            return ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON).header("X-Cache", "MISS").body(resp.body());
        } catch (Exception e) {
            log.debug("titiler proxy failed: {}", e.getMessage());
            return ResponseEntity.status(502).body(Map.of("error", "TiTiler unavailable"));
        }
    }

    @RequestMapping(value = "/source/{token}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public void source(@PathVariable("token") String token, jakarta.servlet.http.HttpServletRequest request,
                       jakarta.servlet.http.HttpServletResponse output) throws Exception {
        SourceEntry source = sources.get(token);
        if (source == null || System.currentTimeMillis() - source.at() > 3_600_000) {
            output.sendError(404);
            return;
        }
        String range = request.getHeader("Range");
        if (range != null && !range.matches("bytes=\\d+-\\d*")) {
            output.sendError(416);
            return;
        }
        com.military.intelligence.service.collector.PublicHttpFetch.get(source.uri(), request.getMethod(), range, (uri, response) -> {
            output.setStatus(response.getCode());
            for (String header : java.util.List.of("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified")) {
                if (response.getFirstHeader(header) != null) output.setHeader(header, response.getFirstHeader(header).getValue());
            }
            if (!"HEAD".equals(request.getMethod()) && response.getEntity() != null) {
                final long cap = 32L * 1024 * 1024;
                if (response.getEntity().getContentLength() > cap) {
                    output.reset();
                    output.sendError(413, "Use byte ranges for large rasters");
                    return null;
                }
                try (var input = response.getEntity().getContent()) {
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        total += read;
                        if (total > cap) throw new java.io.IOException("Tile source exceeds range cap");
                        output.getOutputStream().write(buffer, 0, read);
                    }
                }
            }
            return null;
        });
    }
}
