package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.collector.DocumentCollector;
import com.military.intelligence.service.collector.ObservationCollector;
import com.military.intelligence.service.collector.StructuredCollector;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class IntakeServiceTest {

    private IntakeService service() {
        EvidenceRepository ev = Mockito.mock(EvidenceRepository.class);
        Mockito.when(ev.save(any())).thenAnswer(i -> i.getArgument(0));
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(true);
        return new IntakeService(ev, inv, new DocumentCollector(),
                new StructuredCollector(), new ObservationCollector(), new RlsService());
    }

    @Test
    void documentTextOnly() {
        Evidence e = service().intakeDocument(UUID.randomUUID(),
                Map.of("text", "Watchdog bulletin alleges clearing in June", "publisher", "River Watch"));
        assertEquals("DOCUMENT", e.getSourceType());
        assertEquals("DOCUMENT_INTAKE", e.getIngestMethod());
        assertEquals("THIRD_PARTY_REPORT", e.getStrength());
        assertFalse(e.getSynthetic());
        assertNotNull(e.getSha256());
    }

    @Test
    void documentNeedsTextOrUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> service().intakeDocument(null, Map.of("publisher", "x")));
    }

    @Test
    void ssrfTargetsRejectedWithoutNetwork() {
        assertThrows(IllegalArgumentException.class, () -> service().intakeDocument(null,
                Map.of("sourceUrl", "file:///etc/passwd")));
        assertThrows(IllegalArgumentException.class, () -> service().intakeDocument(null,
                Map.of("sourceUrl", "http://localhost:8080/admin")));
        assertThrows(IllegalArgumentException.class, () -> service().intakeDocument(null,
                Map.of("sourceUrl", "http://169.254.169.254/latest/meta-data")));
    }

    @Test
    void structuredCsvAndJson() {
        var csv = new MockMultipartFile("file", "permits.csv", "text/csv",
                "site,zone\nsolvane,east\n".getBytes());
        Evidence e = service().intakeStructured(null, csv, "permit office");
        assertEquals("STRUCTURED", e.getSourceType());
        assertTrue(e.getTransformChain().contains("rows=1"));

        var bad = new MockMultipartFile("file", "evil.exe", "application/octet-stream", new byte[]{1});
        assertThrows(IllegalArgumentException.class,
                () -> service().intakeStructured(null, bad, null));
    }

    @Test
    void structuredOversizeStreamRejected() {
        byte[] big = new byte[(int) (StructuredCollector.MAX_FILE_BYTES + 1024)];
        java.util.Arrays.fill(big, (byte) 'a');
        var f = new MockMultipartFile("file", "big.csv", "text/csv", big);
        assertThrows(IllegalArgumentException.class,
                () -> service().intakeStructured(null, f, null));
    }

    @Test
    void structuredJsonCountsHonestly() {
        // Escaped quotes + nesting: the old brace-counter returned 3, real answer is 2.
        String tricky = "[{\"a\":\"x,\\\"y\"},{\"b\":[1,2]}]";
        var f = new MockMultipartFile("file", "d.json", "application/json",
                tricky.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Evidence e = service().intakeStructured(null, f, null);
        assertTrue(e.getTransformChain().contains("rows=2"));

        var empty = new MockMultipartFile("file", "e.json", "application/json", "[]".getBytes());
        assertThrows(IllegalArgumentException.class,
                () -> service().intakeStructured(null, empty, null));
    }

    @Test
    void observationIsAnalystJudgment() {
        Evidence e = service().intakeObservation(UUID.randomUUID(), Map.of(
                "text", "Shadow angle suggests morning capture",
                "timePrecision", "day", "analyst", "analyst-1"));
        assertEquals("ANALYST_JUDGMENT", e.getStrength());
        assertEquals("ANALYST_CREATED", e.getIngestMethod());
        assertThrows(IllegalArgumentException.class, () -> service().intakeObservation(null,
                Map.of("text", "x", "timePrecision", "hour")));
    }

    @Test
    void unknownInvestigationRejected() {
        EvidenceRepository ev = Mockito.mock(EvidenceRepository.class);
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(false);
        var s = new IntakeService(ev, inv, new DocumentCollector(),
                new StructuredCollector(), new ObservationCollector(), new RlsService());
        assertThrows(IllegalArgumentException.class, () -> s.intakeObservation(
                UUID.randomUUID(), Map.of("text", "note")));
    }

    @Test
    void threeTimesRecordedSeparately() {
        Evidence doc = service().intakeDocument(null, Map.of(
                "text", "Bulletin text",
                "reportTime", "2026-06-15T00:00:00Z"));
        assertNotNull(doc.getReportTime());
        assertNull(doc.getEventTime());
        assertEquals("date_only", doc.getTemporalQuality());

        Evidence obs = service().intakeObservation(null, Map.of(
                "text", "Saw clearing",
                "observedAt", "2026-06-16T08:00:00Z",
                "eventTime", "2026-06-14T00:00:00Z",
                "timePrecision", "day"));
        assertNotNull(obs.getObservedAt());
        assertNotNull(obs.getEventTime());
        assertEquals("inferred", obs.getTemporalQuality());

        assertThrows(IllegalArgumentException.class, () -> service().intakeDocument(null,
                Map.of("text", "x", "reportTime", "June sometime")));
    }
}
