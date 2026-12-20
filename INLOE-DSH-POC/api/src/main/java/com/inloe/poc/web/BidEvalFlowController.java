package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.ConfirmRubricRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.CreateFlowRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest;
import com.inloe.poc.bid.flow.BidEvalFlowException;
import com.inloe.poc.bid.flow.BidEvalFlowReport;
import com.inloe.poc.bid.flow.BidEvalFlowService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 标书评标流程编排 REST API：定义查询、创建（异步执行）、详情、确认评分表、取消与报告。
 * 所有接口需登录；写操作遵循会话 Cookie + CSRF，数据范围按租户/组织过滤。
 */
@RestController
@RequestMapping("/api/bid-eval-flows")
public class BidEvalFlowController {

    private static final MediaType HTML_UTF8 = MediaType.parseMediaType("text/html;charset=UTF-8");

    private final BidEvalFlowService flows;

    public BidEvalFlowController(BidEvalFlowService flows) {
        this.flows = flows;
    }

    @GetMapping("/definition")
    public Map<String, Object> definition() {
        return flows.definition();
    }

    @GetMapping
    public Map<String, Object> list(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return flows.list(user, projectId, limit);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @Valid @RequestBody CreateFlowRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(flows.create(user, request));
    }

    @GetMapping("/templates")
    public Map<String, Object> listTemplates(@AuthenticationPrincipal PilotUserPrincipal user) {
        return flows.listTemplates(user);
    }

    @GetMapping("/templates/{templateId}")
    public Map<String, Object> getTemplate(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String templateId) {
        return flows.getTemplate(user, templateId);
    }

    @PostMapping("/templates")
    public Map<String, Object> saveTemplate(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @Valid @RequestBody SaveTemplateRequest request) {
        return flows.saveTemplate(user, request);
    }

    @GetMapping("/{flowId}")
    public Map<String, Object> get(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String flowId) {
        return flows.get(user, flowId);
    }

    @PostMapping("/{flowId}/rubric/confirm")
    public Map<String, Object> confirmRubric(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String flowId,
            @RequestBody(required = false) ConfirmRubricRequest request) {
        return flows.confirmRubric(user, flowId, request);
    }

    @PostMapping("/{flowId}/cancel")
    public Map<String, Object> cancel(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String flowId) {
        return flows.cancel(user, flowId);
    }

    @GetMapping("/{flowId}/report")
    public ResponseEntity<?> report(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String flowId,
            @RequestParam(value = "format", defaultValue = "json") String format) {
        Map<String, Object> report = flows.report(user, flowId);
        if ("html".equalsIgnoreCase(format)) {
            return ResponseEntity.ok().contentType(HTML_UTF8).body(BidEvalFlowReport.html(report));
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(report);
    }

    @ExceptionHandler(BidEvalFlowException.class)
    public ResponseEntity<Map<String, Object>> flowError(BidEvalFlowException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", Map.of("code", "FORBIDDEN",
                        "message", e.getMessage() == null ? "无权执行该操作" : e.getMessage())));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err -> err.getField() + " " + err.getDefaultMessage())
                .orElse("请求参数不合法");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", message)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", "请求体不是合法的 JSON")));
    }
}
