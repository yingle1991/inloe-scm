package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * DSH Inloe 插件兼容接口：记忆读写走 /memory/v1/*，受管模型与扩展目录返回空配置，/health 供网关状态探测。
 * 认证沿用现有 Bearer 令牌（插件登录后携带的 Java API 令牌）。
 */
@RestController
public class InloeCompatController {

    static final int MAX_ENTRIES = 50;
    static final int MAX_TEXT_LEN = 500;
    static final int MAX_ID_LEN = 64;

    private final UserMemoryStore memories;

    public InloeCompatController(UserMemoryStore memories) {
        this.memories = memories;
    }

    public record EntryRequest(String id, String text, String source) {
    }

    public record MemorySetRequest(Boolean enabled, List<EntryRequest> entries) {
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("service", "inloe-api");
        return body;
    }

    @GetMapping("/memory/v1/get")
    public UserMemoryStore.Memory getMemory(@AuthenticationPrincipal PilotUserPrincipal user) {
        return memories.get(user.tenantId(), user.userId());
    }

    @PostMapping("/memory/v1/set")
    public UserMemoryStore.Memory setMemory(
            @RequestBody MemorySetRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        if (request == null || request.enabled() == null) {
            throw new MemoryValidationException("enabled 应为布尔值");
        }
        if (request.entries() == null) {
            throw new MemoryValidationException("entries 应为数组");
        }
        if (request.entries().size() > MAX_ENTRIES) {
            throw new MemoryValidationException("记忆条目最多 " + MAX_ENTRIES + " 条");
        }
        Set<String> ids = new HashSet<>();
        List<UserMemoryStore.Entry> submitted = new ArrayList<>();
        for (EntryRequest item : request.entries()) {
            if (item == null) {
                throw new MemoryValidationException("记忆条目格式无效");
            }
            String text = item.text() == null ? "" : item.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > MAX_TEXT_LEN) {
                throw new MemoryValidationException("单条记忆最长 " + MAX_TEXT_LEN + " 字");
            }
            String id = item.id() == null ? "" : item.id().trim();
            if (id.length() > MAX_ID_LEN) {
                throw new MemoryValidationException("记忆条目 id 过长");
            }
            if (!id.isEmpty() && !ids.add(id)) {
                throw new MemoryValidationException("记忆条目 id 重复");
            }
            String source = item.source() == null ? "" : item.source().trim();
            submitted.add(new UserMemoryStore.Entry(id, text, source, null, null));
        }
        return memories.save(user.tenantId(), user.userId(), user.username(), request.enabled(), submitted);
    }

    @PostMapping("/memory/v1/clear")
    public UserMemoryStore.Memory clearMemory(@AuthenticationPrincipal PilotUserPrincipal user) {
        return memories.clear(user.tenantId(), user.userId());
    }

    @GetMapping("/managed/v1/get")
    public Map<String, Object> managed(@RequestParam(required = false) String app) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app", app == null || app.isBlank() ? "inloe" : app);
        body.put("managed", false);
        body.put("sections", List.of());
        return body;
    }

    @GetMapping("/packages/v1/list")
    public Map<String, Object> packages() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("packages", List.of());
        return body;
    }

    @ExceptionHandler(MemoryValidationException.class)
    public ResponseEntity<Map<String, Object>> invalid(MemoryValidationException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", e.getMessage())));
    }

    public static class MemoryValidationException extends RuntimeException {
        public MemoryValidationException(String message) {
            super(message);
        }
    }
}
