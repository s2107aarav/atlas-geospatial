package com.military.intelligence.service.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;

/**
 * Structured files: CSV snapshots and JSON arrays from public datasets.
 * One evidence row per FILE (with row count in the transform chain), never
 * silent row-level entity creation — rows become entities only through the
 * explicit entity API with its PERSON-kind ban intact. 5MB cap.
 */
@Component
public class StructuredCollector implements EvidenceCollector {

    public static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    /** Upper bound on counted rows: prevents absurd transform_chain claims. */
    static final int MAX_ROWS = 200_000;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public String ingestMethod() {
        return "STRUCTURED_INTAKE";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        Object fo = input.get("file");
        if (!(fo instanceof MultipartFile file) || file.isEmpty()) {
            throw new IllegalArgumentException("A non-empty .csv or .json file is required");
        }
        String name = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String lower = name.toLowerCase();
        if (!lower.endsWith(".csv") && !lower.endsWith(".json")) {
            throw new IllegalArgumentException("Only .csv and .json structured files are supported");
        }
        try {
            // Stream with a hard cap: getSize() is client-supplied and getBytes()
            // would materialize an unbounded body on heap. Read at most MAX+1.
            byte[] bytes = readCapped(file);
            int rows = lower.endsWith(".csv")
                    ? countCsvRows(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                    : countJsonRows(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            Evidence e = new Evidence();
            e.setId(UUID.randomUUID());
            e.setInvestigationId(investigationId);
            e.setSourceType("STRUCTURED");
            e.setSourceUri(name);
            e.setPublisher((String) input.get("publisher"));
            e.setMime(lower.endsWith(".csv") ? "text/csv" : "application/json");
            e.setSha256(CollectorSupport.sha256(bytes));
            e.setIngestMethod("STRUCTURED_INTAKE");
            e.setTransformChain("[\"structured-intake rows=" + rows + "\"]");
            e.setStrength("THIRD_PARTY_REPORT");
            e.setSynthetic(false);
            e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
            e.setTimePrecision("unknown");
            return e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Structured file could not be read: " + e.getMessage());
        }
    }

    static byte[] readCapped(MultipartFile file) throws java.io.IOException {
        try (InputStream in = file.getInputStream();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FILE_BYTES) {
                    throw new IllegalArgumentException("Structured file exceeds 5MB cap");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    static int countCsvRows(String text) {
        String[] lines = text.split("\r?\n");
        int data = 0;
        for (int i = 1; i < lines.length; i++) {
            if (!lines[i].isBlank()) {
                data++;
                if (data > MAX_ROWS) {
                    throw new IllegalArgumentException("CSV exceeds " + MAX_ROWS + " rows");
                }
            }
        }
        if (lines.length < 2 || data == 0) {
            throw new IllegalArgumentException("CSV has no data rows (needs header + rows)");
        }
        return data;
    }

    static int countJsonRows(String text) {
        // Real parser, not brace-counting: escaped quotes and nesting used to miscount.
        final JsonNode node;
        try {
            node = JSON.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException("JSON could not be parsed");
        }
        if (node.isArray()) {
            if (node.size() == 0) {
                throw new IllegalArgumentException("JSON array is empty");
            }
            if (node.size() > MAX_ROWS) {
                throw new IllegalArgumentException("JSON exceeds " + MAX_ROWS + " rows");
            }
            return node.size();
        }
        if (node.isObject()) return 1;
        throw new IllegalArgumentException("JSON must be an array or object");
    }
}
