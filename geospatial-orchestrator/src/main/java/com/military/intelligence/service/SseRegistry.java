package com.military.intelligence.service;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.*;

@Service
public class SseRegistry {
    private final Map<UUID, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final List<SseEmitter> globalEmitters = new CopyOnWriteArrayList<>();
    private final ExecutorService[] lanes = new ExecutorService[8];
    private static final int MAX_GLOBAL_EMITTERS = 200;
    private static final int MAX_EMITTERS_PER_TASK = 10;
    private static final int MAX_TRACKED_TASKS = 5000;

    public SseRegistry() {
        for (int i = 0; i < lanes.length; i++) {
            lanes[i] = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(256), r -> {
                        Thread t = new Thread(r, "sse-send");
                        t.setDaemon(true);
                        return t;
                    }, new ThreadPoolExecutor.AbortPolicy());
        }
    }

    public synchronized void register(UUID taskId, SseEmitter emitter) {
        if ((!emitters.containsKey(taskId) && emitters.size() >= MAX_TRACKED_TASKS)
                || emitters.getOrDefault(taskId, List.of()).size() >= MAX_EMITTERS_PER_TASK) {
            emitter.completeWithError(new IllegalStateException("SSE subscription limit reached"));
            return;
        }
        emitters.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(taskId, emitter));
        emitter.onTimeout(() -> remove(taskId, emitter));
        emitter.onError(e -> remove(taskId, emitter));
    }

    private synchronized void remove(UUID taskId, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(taskId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(taskId, list);
        }
    }

    public synchronized void registerGlobal(SseEmitter emitter) {
        if (globalEmitters.size() >= MAX_GLOBAL_EMITTERS) {
            emitter.completeWithError(new IllegalStateException("SSE subscription limit reached"));
            return;
        }
        globalEmitters.add(emitter);
        emitter.onCompletion(() -> globalEmitters.remove(emitter));
        emitter.onTimeout(() -> globalEmitters.remove(emitter));
        emitter.onError(e -> globalEmitters.remove(emitter));
    }

    private void send(SseEmitter emitter, Object payload, Runnable remove) {
        try {
            lanes[Math.floorMod(System.identityHashCode(emitter), lanes.length)].execute(() -> {
                try { emitter.send(SseEmitter.event().name("status").data(payload)); }
                catch (Exception e) { remove.run(); emitter.completeWithError(e); }
            });
        } catch (RejectedExecutionException e) {
            remove.run();
            emitter.completeWithError(new IllegalStateException("Live update queue full; reconnect"));
        }
    }

    public synchronized void sendEvent(UUID taskId, Object payload) {
        for (SseEmitter emitter : emitters.getOrDefault(taskId, List.of())) {
            send(emitter, payload, () -> remove(taskId, emitter));
        }
        for (SseEmitter emitter : globalEmitters) {
            send(emitter, payload, () -> globalEmitters.remove(emitter));
        }
    }

    @PreDestroy
    public void close() { for (ExecutorService lane : lanes) lane.shutdownNow(); }
}
