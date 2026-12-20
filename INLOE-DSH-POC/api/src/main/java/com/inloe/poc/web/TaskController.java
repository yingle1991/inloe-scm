package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPage;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务侧任务 API。授权、网关调用、落库与审计统一由 TaskService 完成。
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService tasks;

    public TaskController(TaskService tasks) {
        this.tasks = tasks;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @Valid @RequestBody ApiDtos.CreateTaskRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return ResponseEntity.accepted().body(tasks.create(request, user));
    }

    @GetMapping
    public TaskPage list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "state", required = false) List<String> state,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "keyword", required = false) String keyword,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.list(
                TaskQueryParser.parse(page, size, state, projectId, from, to, keyword), user);
    }

    @ExceptionHandler(TaskQueryParser.InvalidQueryException.class)
    public ResponseEntity<Map<String, Object>> invalidQuery(TaskQueryParser.InvalidQueryException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }

    @ExceptionHandler(TaskDomains.InvalidTaskRequestException.class)
    public ResponseEntity<Map<String, Object>> invalidTask(TaskDomains.InvalidTaskRequestException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }

    @ExceptionHandler(TaskNotFoundException.class)
    public ResponseEntity<Map<String, Object>> notFound(TaskNotFoundException e) {
        return ResponseEntity.status(404)
                .body(Map.of("error", Map.of("code", "TASK_NOT_FOUND", "message", e.getMessage())));
    }

    @GetMapping("/{taskId}")
    public Map<String, Object> get(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.get(taskId, user);
    }

    @GetMapping("/{taskId}/result")
    public ResponseEntity<Map<String, Object>> exportResult(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        ResultExport export = tasks.exportResult(taskId, user);
        String safeId = taskId.replaceAll("[^A-Za-z0-9_-]", "_");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"task_" + safeId + "_result.json\"")
                .header("X-Result-Schema-Version", String.valueOf(export.schemaVersion()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(export.body());
    }

    @ExceptionHandler(ResultNotReadyException.class)
    public ResponseEntity<Map<String, Object>> resultNotReady(ResultNotReadyException e) {
        return ResponseEntity.status(409)
                .body(Map.of("error", Map.of("code", "RESULT_NOT_READY", "message", e.getMessage())));
    }

    @GetMapping("/{taskId}/result/coverage.csv")
    public ResponseEntity<byte[]> exportCoverage(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        CoverageExport export = tasks.exportCoverage(taskId, user);
        String safeId = taskId.replaceAll("[^A-Za-z0-9_-]", "_");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"task_" + safeId + "_coverage.csv\"")
                .header("X-Coverage-Rows", String.valueOf(export.rows()))
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(export.body());
    }

    @ExceptionHandler(CoverageNotFoundException.class)
    public ResponseEntity<Map<String, Object>> coverageNotFound(CoverageNotFoundException e) {
        return ResponseEntity.status(404)
                .body(Map.of("error", Map.of("code", "COVERAGE_NOT_FOUND", "message", e.getMessage())));
    }

    @ExceptionHandler(ResultNotFoundException.class)
    public ResponseEntity<Map<String, Object>> resultNotFound(ResultNotFoundException e) {
        return ResponseEntity.status(404)
                .body(Map.of("error", Map.of("code", "RESULT_NOT_FOUND", "message", e.getMessage())));
    }

    @PostMapping("/{taskId}/approve")
    public Map<String, Object> approve(
            @PathVariable String taskId,
            @Valid @RequestBody ApiDtos.ApprovalRequest approval,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.approve(taskId, approval, user);
    }

    @PostMapping("/{taskId}/cancel")
    public Map<String, Object> cancel(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.cancel(taskId, user);
    }
}
