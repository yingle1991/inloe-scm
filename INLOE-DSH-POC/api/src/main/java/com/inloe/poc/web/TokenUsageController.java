package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.token.TokenUsageDtos;
import com.inloe.poc.token.TokenUsageException;
import com.inloe.poc.token.TokenUsageService;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Token 用量统计与模型单价管理；用户上报走登录身份，统计与单价仅管理员可见。 */
@RestController
@RequestMapping("/api/token-usage")
public class TokenUsageController {

    private final TokenUsageService service;
    private final TaskPersistence persistence;

    public TokenUsageController(TokenUsageService service, TaskPersistence persistence) {
        this.service = service;
        this.persistence = persistence;
    }

    @PostMapping("/report")
    public TokenUsageDtos.IngestResult report(
            @RequestBody(required = false) TokenUsageDtos.UsageBatchRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.reportForUser(user, request);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam(value = "providerId", required = false) String providerId,
            @RequestParam(value = "model", required = false) String model,
            @RequestParam(value = "groupBy", required = false) String groupBy,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return service.overview(user.tenantId(), new TokenUsageDtos.UsageQuery(
                from, to, source, userId, orgId, providerId, model, groupBy, null, null));
    }

    @GetMapping("/records")
    public Map<String, Object> records(
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam(value = "providerId", required = false) String providerId,
            @RequestParam(value = "model", required = false) String model,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return service.records(user.tenantId(), new TokenUsageDtos.UsageQuery(
                from, to, source, userId, orgId, providerId, model, null, page, size));
    }

    @GetMapping("/prices")
    public Map<String, Object> prices(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return Map.of("items", service.listPrices(user.tenantId()));
    }

    @PutMapping("/prices")
    public Map<String, Object> savePrices(
            @Valid @RequestBody TokenUsageDtos.PriceBatchRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        List<Map<String, Object>> items = service.savePrices(user.tenantId(), user.userId(), request);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("itemCount", request == null || request.items() == null ? 0 : request.items().size());
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN",
                "TOKEN_PRICES_UPDATED", "inloe_model_price", detail);
        return Map.of("items", items);
    }

    private static void requireAdmin(PilotUserPrincipal user) {
        if (user == null || !"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("Token 用量统计仅管理员可查看或维护");
        }
    }

    @ExceptionHandler(TokenUsageException.class)
    public ResponseEntity<Map<String, Object>> usageError(TokenUsageException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank()
                ? "无权访问该资源" : e.getMessage();
        return ResponseEntity.status(403)
                .body(Map.of("error", Map.of("code", "FORBIDDEN", "message", message)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        String message = "参数校验失败";
        FieldError fieldError = e.getBindingResult().getFieldError();
        if (fieldError != null && fieldError.getDefaultMessage() != null) {
            message = fieldError.getDefaultMessage();
        } else if (!e.getBindingResult().getAllErrors().isEmpty()) {
            String defaultMessage = e.getBindingResult().getAllErrors().get(0).getDefaultMessage();
            if (defaultMessage != null && !defaultMessage.isBlank()) {
                message = defaultMessage;
            }
        }
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "TOKEN_USAGE_INVALID", "message", message)));
    }
}
