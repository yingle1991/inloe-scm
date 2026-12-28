package com.inloe.poc.app;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 应用工坊 REST：应用目录、版本、部署生命周期、访问策略、预览与日志。会话身份由 Spring Security 提供。 */
@RestController
@RequestMapping("/api/apps")
public class AppController {

    private final AppService service;

    public AppController(AppService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Object> list(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "false") boolean mine) {
        AppService.Actor actor = actor(user);
        List<Map<String, Object>> items = service.listApps(actor, keyword, mine);
        return Map.of("items", items, "total", items.size());
    }

    @GetMapping("/{appId}")
    public Map<String, Object> detail(@PathVariable long appId, @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.detail(appId, actor(user));
    }

    @PutMapping("/{appId}/access")
    public Map<String, Object> access(@PathVariable long appId,
            @RequestBody(required = false) AccessRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        AccessRequest body = request == null ? new AccessRequest(null, null, null) : request;
        return service.setAccess(actor(user), appId, body.accessMode(), body.roles(), body.users());
    }

    @PostMapping("/{appId}/deploy")
    public Map<String, Object> deploy(@PathVariable long appId,
            @RequestBody(required = false) DeployRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.deploy(actor(user), appId, request == null ? null : request.version(), null, null, null);
    }

    @PostMapping("/{appId}/rollback")
    public Map<String, Object> rollback(@PathVariable long appId, @RequestBody RollbackRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        if (request == null || request.version() == null) {
            throw AppException.badRequest("回滚必须指定版本号");
        }
        return service.rollback(actor(user), appId, request.version());
    }

    @PostMapping("/{appId}/stop")
    public Map<String, Object> stop(@PathVariable long appId, @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.stop(actor(user), appId);
    }

    @PostMapping("/{appId}/restart")
    public Map<String, Object> restart(@PathVariable long appId, @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.restart(actor(user), appId);
    }

    @DeleteMapping("/{appId}")
    public Map<String, Object> delete(@PathVariable long appId, @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.delete(actor(user), appId);
    }

    @GetMapping("/{appId}/logs")
    public Map<String, Object> logs(@PathVariable long appId,
            @RequestParam(required = false, defaultValue = "200") int tail,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        List<Map<String, Object>> lines = service.logs(appId, actor(user), tail);
        return Map.of("items", lines, "total", lines.size());
    }

    @PutMapping("/{appId}/bindings")
    public Map<String, Object> bindings(@PathVariable long appId, @RequestBody(required = false) BindingsRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return service.setBindings(actor(user), appId, request == null ? List.of() : request.agents());
    }

    @GetMapping("/{appId}/preview")
    public ResponseEntity<String> preview(@PathVariable long appId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        AppService.PreviewFile file = service.previewFile(appId, actor(user), "index.html");
        return previewResponse(file);
    }

    /** 预览页相对资源（styles.css/app.js 等）同源加载，便于在工坊内直接看完整效果。 */
    @GetMapping("/{appId}/preview/{file:.+}")
    public ResponseEntity<String> previewAsset(@PathVariable long appId, @PathVariable String file,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return previewResponse(service.previewFile(appId, actor(user), file));
    }

    private static ResponseEntity<String> previewResponse(AppService.PreviewFile file) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Content-Security-Policy",
                        "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:; connect-src 'none'; "
                                + "img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; "
                                + "script-src 'self' 'unsafe-inline' 'unsafe-eval'; frame-ancestors 'self'")
                .body(file.content());
    }

    private static AppService.Actor actor(PilotUserPrincipal user) {
        return AppService.Actor.of(user, null);
    }

    @ExceptionHandler(AppException.class)
    public ResponseEntity<Map<String, Object>> handle(AppException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> unavailable(DataAccessException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", Map.of("code", "APP_STORE_UNAVAILABLE",
                        "message", "应用工坊数据表尚未初始化或暂不可用，请先执行 db/migrations/20261240_app_workshop.sql")));
    }

    public record AccessRequest(String accessMode, List<String> roles, List<String> users) {
    }

    public record DeployRequest(Integer version) {
    }

    public record RollbackRequest(Integer version) {
    }

    public record BindingsRequest(List<String> agents) {
    }
}
