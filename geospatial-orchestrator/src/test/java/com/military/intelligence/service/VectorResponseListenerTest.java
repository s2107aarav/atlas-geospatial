package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.domain.TaskMetric;
import com.military.intelligence.domain.VectorResponsePayload;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.TacticalTerrainRepository;
import com.military.intelligence.repository.TaskMetricRepository;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.util.Collections;
import java.util.stream.IntStream;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VectorResponseListenerTest {

    private VectorResponseListener listener;
    private TacticalTerrainRepository repository;
    private StateManager stateManager;
    private SseRegistry sseRegistry;
    private ObjectMapper objectMapper;
    private TaskMetricRepository taskMetricRepository;
    private Channel channel;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(TacticalTerrainRepository.class);
        stateManager = Mockito.mock(StateManager.class);
        sseRegistry = Mockito.mock(SseRegistry.class);
        objectMapper = new ObjectMapper();
        taskMetricRepository = Mockito.mock(TaskMetricRepository.class);
        channel = Mockito.mock(Channel.class);

        listener = new VectorResponseListener(repository, sseRegistry, stateManager, taskMetricRepository, objectMapper);
    }

    @Test
    void testTaskMetricsCalculation() throws Exception {
        UUID taskId = UUID.randomUUID();
        long queuedAt = System.currentTimeMillis() - 1000;
        long dispatchedAt = queuedAt + 200;
        long embeddingCompletedAt = dispatchedAt + 500;

        Map<String, Object> filters = new HashMap<>();
        filters.put("queuedAt", queuedAt);
        StatePayload state = new StatePayload(null, null, null, null, filters);
        Mockito.when(stateManager.getState(taskId)).thenReturn(state);

        Mockito.when(repository.findNearestNeighborsNative(
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyDouble(), Mockito.any(), Mockito.anyString(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyString(), Mockito.any()
        )).thenReturn(Collections.emptyList());

        VectorResponsePayload payload = new VectorResponsePayload();
        payload.setTaskId(taskId);
        payload.setVector(IntStream.range(0, 768).mapToObj(index -> 0.5f).toList());
        payload.setDispatchedAt(dispatchedAt);
        payload.setEmbeddingCompletedAt(embeddingCompletedAt);
        payload.setModelId("ibm-nasa-geospatial/Prithvi-EO-1.0-100M");
        payload.setModelVersion("1.1.0-s2-hls6-physical");
        payload.setModelRevision("f3a9ea7a1723621b0aeceb4de993093704d712c5");
        payload.setBandConfiguration("B02,B03,B04,B8A,B11,B12");
        payload.setEmbeddingDim(768);
        payload.setIsPretrained(true);

        byte[] body = objectMapper.writeValueAsBytes(payload);
        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(1L);
        Message message = new Message(body, props);

        listener.receiveVector(payload, channel, message);

        ArgumentCaptor<TaskMetric> metricCaptor = ArgumentCaptor.forClass(TaskMetric.class);
        Mockito.verify(taskMetricRepository, Mockito.times(1)).save(metricCaptor.capture());

        TaskMetric metric = metricCaptor.getValue();
        assertNotNull(metric);
        assertTrue(metric.getEmbeddingTimeMs() >= 500);
    }

    @Test
    void retrievalLedgerMarksSyntheticResultsWithMatchingProvenanceTier() throws Exception {
        EvidenceRepository evidenceRepository = Mockito.mock(EvidenceRepository.class);
        listener = new VectorResponseListener(repository, sseRegistry, stateManager,
                taskMetricRepository, objectMapper, evidenceRepository);

        org.springframework.test.util.ReflectionTestUtils.setField(listener, "rls", new RlsService());
        UUID taskId = UUID.randomUUID();
        withState(taskId);
        Object[] row = new Object[19];
        row[0] = "Forest/Forest_1.png";
        row[1] = 0.0;
        row[2] = 0.0;
        row[3] = 0.95;
        row[4] = "Forest";
        row[5] = 0.6f;
        row[6] = 0.1f;
        row[7] = 0.3f;
        row[8] = 0.8;
        row[9] = 0.4;
        row[10] = 0.5;
        row[11] = 0.82;
        row[13] = "ibm-nasa-geospatial/Prithvi-EO-1.0-100M";
        row[14] = "1.1.0-s2-hls6-physical";
        row[18] = "synthetic";
        Mockito.when(repository.findNearestNeighborsNative(
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyDouble(), Mockito.any(), Mockito.anyString(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyString(), Mockito.any()
        )).thenReturn(Collections.singletonList(row));

        VectorResponsePayload payload = new VectorResponsePayload();
        payload.setTaskId(taskId);
        payload.setVector(IntStream.range(0, 768).mapToObj(index -> 0.5f).toList());
        payload.setDispatchedAt(System.currentTimeMillis() - 700);
        payload.setEmbeddingCompletedAt(System.currentTimeMillis() - 200);
        payload.setModelId("ibm-nasa-geospatial/Prithvi-EO-1.0-100M");
        payload.setModelVersion("1.1.0-s2-hls6-physical");
        payload.setModelRevision("f3a9ea7a1723621b0aeceb4de993093704d712c5");
        payload.setBandConfiguration("B02,B03,B04,B8A,B11,B12");
        payload.setEmbeddingDim(768);
        payload.setIsPretrained(true);

        listener.receiveVector(payload, channel, new Message(new byte[0], new MessageProperties()));

        ArgumentCaptor<Evidence> evidenceCaptor = ArgumentCaptor.forClass(Evidence.class);
        Mockito.verify(evidenceRepository).saveAndFlush(evidenceCaptor.capture());
        Evidence evidence = evidenceCaptor.getValue();
        assertTrue(evidence.getSynthetic());
        assertEquals("SYNTHETIC", evidence.getProvenanceClass());
    }

    @Test
    void testRejectsInvalidModelOrDimension() throws Exception {
        VectorResponsePayload invalidPayload = new VectorResponsePayload();
        invalidPayload.setTaskId(UUID.randomUUID());
        invalidPayload.setModelId("fake-model");
        invalidPayload.setVector(IntStream.range(0, 512).mapToObj(index -> 0.5f).toList());
        invalidPayload.setEmbeddingDim(512);

        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(42L);
        Message message = new Message(new byte[0], props);

        listener.receiveVector(invalidPayload, channel, message);

        // Assert rejection to Dead Letter Queue (DLQ) via basicNack
        Mockito.verify(channel).basicNack(42L, false, false);
    }

    @Test
    void testMissingStateFailsClosedWithoutSearch() throws Exception {
        UUID taskId = UUID.randomUUID();
        Mockito.when(stateManager.getState(taskId)).thenReturn(null);

        VectorResponsePayload payload = new VectorResponsePayload();
        payload.setTaskId(taskId);
        payload.setVector(IntStream.range(0, 768).mapToObj(index -> 0.5f).toList());
        payload.setModelId("ibm-nasa-geospatial/Prithvi-EO-1.0-100M");
        payload.setModelVersion("1.1.0-s2-hls6-physical");
        payload.setModelRevision("f3a9ea7a1723621b0aeceb4de993093704d712c5");
        payload.setBandConfiguration("B02,B03,B04,B8A,B11,B12");
        payload.setEmbeddingDim(768);
        payload.setIsPretrained(true);

        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(7L);
        Message message = new Message(new byte[0], props);

        listener.receiveVector(payload, channel, message);

        Mockito.verify(channel).basicNack(7L, false, false);
        Mockito.verify(repository, Mockito.never()).findNearestNeighborsNative(
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyDouble(), Mockito.any(),
                Mockito.anyString(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyString(), Mockito.any());
    }

    private VectorResponsePayload v2Payload(String model, String rev, String bands) {
        VectorResponsePayload p = new VectorResponsePayload();
        p.setTaskId(UUID.randomUUID());
        p.setVector(IntStream.range(0, 768).mapToObj(index -> 0.5f).toList());
        p.setDispatchedAt(System.currentTimeMillis() - 700);
        p.setEmbeddingCompletedAt(System.currentTimeMillis() - 200);
        p.setModelId(model);
        p.setModelVersion("2.0.0-hls-6band-tl");
        p.setModelRevision(rev);
        p.setBandConfiguration(bands);
        p.setEmbeddingDim(768);
        p.setIsPretrained(true);
        return p;
    }

    private void withState(UUID taskId) {
        Map<String, Object> filters = new HashMap<>();
        filters.put("queuedAt", System.currentTimeMillis() - 1000);
        Mockito.when(stateManager.getState(taskId))
                .thenReturn(new StatePayload(null, null, null, null, filters));
        Mockito.when(repository.findNearestNeighborsNative(
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyDouble(), Mockito.any(),
                Mockito.anyString(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(), Mockito.anyDouble(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyString(), Mockito.any()
        )).thenReturn(Collections.emptyList());
    }

    @Test
    void testAcceptsPinnedV2Triple() throws Exception {
        VectorResponsePayload p = v2Payload(
                "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL",
                "2c84e383194986040f883cc43d7869002c425e1b",
                "B02,B03,B04,B8A,B11,B12");
        withState(p.getTaskId());
        Message message = new Message(new byte[0], new MessageProperties());

        listener.receiveVector(p, channel, message);

        Mockito.verify(channel, Mockito.never()).basicNack(Mockito.anyLong(), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.verify(taskMetricRepository, Mockito.times(1)).save(Mockito.any(TaskMetric.class));
    }

    @Test
    void testRejectsMixedAndWrongRevisionTriples() throws Exception {
        // v2 model + 1.0 bands: refused (never cosine across spaces)
        VectorResponsePayload mixed = v2Payload(
                "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL",
                "2c84e383194986040f883cc43d7869002c425e1b",
                "B02,B03,B04,B05,B06,B07");
        // v2 model + wrong revision: refused
        VectorResponsePayload badRev = v2Payload(
                "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL",
                "deadbeef",
                "B02,B03,B04,B8A,B11,B12");
        for (VectorResponsePayload p : new VectorResponsePayload[]{mixed, badRev}) {
            MessageProperties props = new MessageProperties();
            props.setDeliveryTag(99L);
            listener.receiveVector(p, channel, new Message(new byte[0], props));
        }
        Mockito.verify(channel, Mockito.times(2)).basicNack(99L, false, false);
    }
}
