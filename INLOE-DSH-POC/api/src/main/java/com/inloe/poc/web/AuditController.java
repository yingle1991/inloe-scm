package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.metrics.TaskMetrics;
import com.inloe.poc.persistence.AuditPage;
import com.inloe.poc.persistence.AuditQuery;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计查询：管理员查本租户全部，其他角色仅本人；detail 原样返回 JSON。
 * 管理员可导出 CSV，导出动作本身也留审计。
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private static final Logger log = LoggerFactory.getLogger(AuditController.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final TaskPersistence persistence;
    private final TaskMetrics metrics;

    public AuditController(TaskPersistence persistence, TaskMetrics metrics) {
        this.persistence = persistence;
        this.metrics = metrics;
    }

    @GetMapping
    public AuditPage list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "actor", required = false) String actor,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "object", required = false) String object,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return persistence.queryAudit(
                AuditQueryParser.parse(page, size, actor, action, object, from, to, user));
    }

    /**
     * 管理员审计导出：固定 10000 行上限，成功写 AUDIT_EXPORTED 审计（失败只告警）。
     */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @RequestParam(value = "actor", required = false) String actor,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "object", required = false) String object,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        AuditQuery query = AuditQueryParser.parseExport(actor, action, object, from, to, user);
        AuditPage page = persistence.queryAudit(query);
        byte[] csv = AuditCsvExporter.toCsv(page.items());
        int rows = page.items() == null ? 0 : Math.min(page.items().size(), AuditCsvExporter.MAX_ROWS);
        recordExportAudit(user, rows);
        metrics.auditExported(rows);
        String filename = "audit_export_" + FILE_TIME.format(LocalDateTime.now(ZONE)) + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Audit-Export-Rows", String.valueOf(rows))
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(csv);
    }

    private void recordExportAudit(PilotUserPrincipal user, int rows) {
        try {
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "AUDIT_EXPORTED", "audit",
                    Map.of("rows", rows, "result", "SUCCESS"));
        } catch (RuntimeException e) {
            log.warn("audit export record failed: {}", e.getMessage());
        }
    }

    @ExceptionHandler(AuditQueryParser.InvalidQueryException.class)
    public ResponseEntity<Map<String, Object>> invalidQuery(AuditQueryParser.InvalidQueryException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }
}
