package com.inloe.poc.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 任务事件落库后向浏览器推送轻量快照，供任务详情页做实时刷新。
 * 只做进程内广播；跨副本时各副本各自消费网关事件流后广播本副本的订阅者。
 */
@Component
public class TaskLiveHub {

    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

    private final TaskPersistence persistence;
    private final ObjectMapper mapper;
    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "inloe-task-live-hub");
        thread.setDaemon(true);
        return thread;
    });

    public TaskLiveHub(TaskPersistence persistence, ObjectMapper mapper) {
        this.persistence = persistence;
        this.mapper = mapper;
        heartbeats.scheduleAtFixedRate(this::ping, 20, 20, TimeUnit.SECONDS);
    }

    public void register(String taskId, SseEmitter emitter) {
        emitters.computeIfAbsent(taskId, key -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(taskId, emitter));
        emitter.onTimeout(() -> remove(taskId, emitter));
        emitter.onError(error -> remove(taskId, emitter));
    }

    public void publish(String taskId) {
        List<SseEmitter> subscribers = emitters.get(taskId);
        if (subscribers == null || subscribers.isEmpty()) {
            return;
        }
        Map<String, Object> snapshot = snapshot(taskId);
        if (snapshot == null) {
            return;
        }
        boolean done = isDone(snapshot);
        for (SseEmitter emitter : subscribers) {
            try {
                emitter.send(SseEmitter.event()
                        .name("update")
                        .data(mapper.writeValueAsString(snapshot), MediaType.APPLICATION_JSON));
                if (done) {
                    emitter.send(SseEmitter.event().name("done").data("ok"));
                    emitter.complete();
                    remove(taskId, emitter);
                }
            } catch (Exception e) {
                remove(taskId, emitter);
            }
        }
    }

    private Map<String, Object> snapshot(String taskId) {
        TaskProjection projection = persistence.findTask(taskId).orElse(null);
        if (projection == null) {
            return null;
        }
        List<TaskEventRecord> events = persistence.recentEvents(taskId, 20);
        List<Map<String, Object>> views = new ArrayList<>(events.size());
        for (int i = events.size() - 1; i >= 0; i--) {
            views.add(EventDescriptions.view(events.get(i)));
        }
        String lastEventId = events.isEmpty() ? "" : events.get(events.size() - 1).eventId();
        String lastEventSeq = events.isEmpty() ? "" : String.valueOf(events.get(events.size() - 1).seq());
        String lastEventLabel = events.isEmpty() ? "" : EventDescriptions.label(events.get(events.size() - 1).type());
        String lastEventDetail = events.isEmpty() ? "" : EventDescriptions.detail(
                events.get(events.size() - 1).type(), events.get(events.size() - 1).payload());
        boolean resultAvailable = projection.result() != null && !projection.result().isEmpty();
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("taskId", taskId);
        snapshot.put("state", projection.state());
        snapshot.put("toolCallCount", projection.toolCallCount());
        snapshot.put("lastEventId", lastEventId);
        snapshot.put("lastEventSeq", lastEventSeq);
        snapshot.put("lastEventLabel", lastEventLabel);
        snapshot.put("lastEventDetail", lastEventDetail);
        snapshot.put("events", views);
        snapshot.put("errorCode", projection.errorCode());
        snapshot.put("resultAvailable", resultAvailable);
        return snapshot;
    }

    private static boolean isDone(Map<String, Object> snapshot) {
        String state = String.valueOf(snapshot.get("state"));
        if (!TERMINAL.contains(state)) {
            return false;
        }
        // COMPLETED 后仍可能补发 RESULT_READY，等结果落库再结束推送
        return !"COMPLETED".equals(state) || Boolean.TRUE.equals(snapshot.get("resultAvailable"));
    }

    private void ping() {
        for (Map.Entry<String, CopyOnWriteArrayList<SseEmitter>> entry : emitters.entrySet()) {
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    remove(entry.getKey(), emitter);
                }
            }
        }
    }

    private void remove(String taskId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> subscribers = emitters.get(taskId);
        if (subscribers == null) {
            return;
        }
        subscribers.remove(emitter);
        if (subscribers.isEmpty()) {
            emitters.remove(taskId, subscribers);
        }
    }

    @PreDestroy
    public void shutdown() {
        heartbeats.shutdownNow();
    }
}
