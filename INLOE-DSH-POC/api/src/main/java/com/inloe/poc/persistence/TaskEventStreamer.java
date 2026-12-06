package com.inloe.poc.persistence;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.config.GatewayProperties;
import jakarta.annotation.PreDestroy;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 订阅网关 SSE 并把事件投影到 MySQL。
 * 断线时带 Last-Event-ID 重连；网关内存缓冲会补发未落库事件，重复事件靠事件主键去重。
 */
@Component
public class TaskEventStreamer {

    private static final Logger log = LoggerFactory.getLogger(TaskEventStreamer.class);
    private static final Set<String> TERMINAL_STATES = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");
    private static final int MAX_FAILURES = 6;

    private final GatewayProperties props;
    private final TaskPersistence persistence;
    private final TaskLiveHub liveHub;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final ExecutorService executor;
    private final Map<String, Future<?>> streams = new ConcurrentHashMap<>();

    public TaskEventStreamer(
            GatewayProperties props, TaskPersistence persistence, TaskLiveHub liveHub, ObjectMapper mapper) {
        this.props = props;
        this.persistence = persistence;
        this.liveHub = liveHub;
        this.mapper = mapper;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "inloe-task-events");
            thread.setDaemon(true);
            return thread;
        });
    }

    public synchronized void start(String taskId, String tenantId) {
        Future<?> running = streams.get(taskId);
        if (running != null && !running.isDone()) {
            return;
        }
        streams.put(taskId, executor.submit(() -> {
            try {
                consume(taskId, tenantId);
            } finally {
                synchronized (this) {
                    streams.remove(taskId);
                }
            }
        }));
    }

    private void consume(String taskId, String tenantId) {
        String lastEventId = null;
        int failures = 0;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(
                                URI.create(props.baseUrl() + "/internal/agent/tasks/" + taskId + "/events"))
                        .header("Accept", "text/event-stream")
                        .header("x-inloe-tenant", tenantId)
                        .timeout(Duration.ofMinutes(30))
                        .GET();
                if (lastEventId != null) {
                    builder.header("Last-Event-ID", lastEventId);
                }
                HttpResponse<InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() == 404) {
                    return;
                }
                if (response.statusCode() != 200) {
                    failures += 1;
                    if (failures > MAX_FAILURES) {
                        return;
                    }
                    pause(failures);
                    continue;
                }
                failures = 0;
                String next = pump(taskId, tenantId, response.body());
                if (next == null) {
                    return;
                }
                lastEventId = next;
            } catch (IOException e) {
                failures += 1;
                if (failures > MAX_FAILURES) {
                    log.warn("event stream for {} stopped after {} failures: {}", taskId, failures, e.getMessage());
                    return;
                }
                pause(failures);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * @return null 表示已到终态、应结束订阅；否则返回最后一条事件 id，用于断线续传
     */
    private String pump(String taskId, String tenantId, InputStream body) throws IOException {
        String lastEventId = null;
        String type = null;
        StringBuilder data = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (data.length() > 0 && type != null) {
                        Map<String, Object> event = mapper.readValue(data.toString(), new TypeReference<>() {
                        });
                        lastEventId = String.valueOf(event.getOrDefault("eventId", ""));
                        persist(taskId, event);
                        if ("RESULT_READY".equals(type)) {
                            return null;
                        }
                        if (isTerminalState(event)) {
                            // 终态之后可能还有 RESULT_READY（成功/业务失败路径），先补拉再结束
                            if (event.get("seq") instanceof Number seq) {
                                catchUp(taskId, tenantId, seq.intValue());
                            }
                            return null;
                        }
                    }
                    type = null;
                    data.setLength(0);
                } else if (line.startsWith("id:")) {
                    lastEventId = line.substring(3).trim();
                } else if (line.startsWith("event:")) {
                    type = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                }
            }
        }
        return lastEventId;
    }

    private void persist(String taskId, Map<String, Object> event) {
        try {
            persistence.recordEvent(taskId, event);
        } catch (RuntimeException e) {
            log.warn("persist event {} for {} failed: {}", event.get("eventId"), taskId, e.getMessage());
        }
        liveHub.publish(taskId);
    }

    private static boolean isTerminalState(Map<String, Object> event) {
        String type = String.valueOf(event.get("type"));
        return "TASK_STATE_CHANGED".equals(type)
                && event.get("payload") instanceof Map<?, ?> payload
                && payload.get("to") != null
                && TERMINAL_STATES.contains(String.valueOf(payload.get("to")));
    }

    /** 终态后补拉剩余事件（典型场景：COMPLETED 之后的 RESULT_READY）。 */
    private void catchUp(String taskId, String tenantId, int afterSeq) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(
                            props.baseUrl() + "/internal/agent/tasks/" + taskId + "/events?format=json&afterSeq=" + afterSeq))
                    .header("x-inloe-tenant", tenantId)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return;
            }
            Map<String, Object> body = mapper.readValue(response.body(), new TypeReference<>() {
            });
            if (body.get("events") instanceof List<?> events) {
                for (Object item : events) {
                    if (item instanceof Map<?, ?> raw) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> event = (Map<String, Object>) raw;
                        persist(taskId, event);
                    }
                }
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("catch-up events for {} after {} failed: {}", taskId, afterSeq, e.getMessage());
        }
    }

    private static void pause(int failures) {
        try {
            Thread.sleep(500L * Math.min(failures, 6));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
