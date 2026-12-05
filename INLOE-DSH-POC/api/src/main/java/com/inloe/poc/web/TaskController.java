package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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

    @GetMapping("/{taskId}")
    public Map<String, Object> get(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.get(taskId, user);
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
