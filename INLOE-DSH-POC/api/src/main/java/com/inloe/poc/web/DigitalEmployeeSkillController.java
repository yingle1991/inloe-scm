package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行业方案数字员工 Skills 维护：登录用户可查看，ADMIN 可编辑/停用/恢复默认/新增自定义技能。
 * 内置技能保留不可删除，网关侧强制拒绝删除内置技能；所有写操作记录审计。
 */
@RestController
@RequestMapping("/api/digital-employees/{agentProfile}/skills")
public class DigitalEmployeeSkillController {

    private final AgentGatewayClient gateway;
    private final TaskPersistence persistence;

    public DigitalEmployeeSkillController(AgentGatewayClient gateway, TaskPersistence persistence) {
        this.gateway = gateway;
        this.persistence = persistence;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(
            @PathVariable String agentProfile,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return ResponseEntity.ok(gateway.listSolutionSkills(agentProfile, user.tenantId()));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @PathVariable String agentProfile,
            @Valid @RequestBody DigitalEmployeeSkillDtos.CreateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dshName", request.dshName());
        body.put("name", request.name());
        body.put("description", request.description());
        if (request.instructions() != null) {
            body.put("instructions", request.instructions());
        }
        if (request.enabled() != null) {
            body.put("enabled", request.enabled());
        }
        Map<String, Object> result = gateway.createSolutionSkill(
                agentProfile, user.tenantId(), user.userId(), body);
        audit(user, "DIGITAL_EMPLOYEE_SKILL_CREATED", agentProfile + "/" + request.dshName(), Map.of(
                "dshName", request.dshName(),
                "name", request.name()));
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PutMapping("/{skillId}")
    public Map<String, Object> update(
            @PathVariable String agentProfile,
            @PathVariable String skillId,
            @Valid @RequestBody DigitalEmployeeSkillDtos.UpdateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> body = new LinkedHashMap<>();
        if (request.dshName() != null) {
            body.put("dshName", request.dshName());
        }
        if (request.name() != null) {
            body.put("name", request.name());
        }
        if (request.description() != null) {
            body.put("description", request.description());
        }
        if (request.instructions() != null) {
            body.put("instructions", request.instructions());
        }
        if (request.enabled() != null) {
            body.put("enabled", request.enabled());
        }
        Map<String, Object> result = gateway.updateSolutionSkill(
                agentProfile, skillId, user.tenantId(), user.userId(), body);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("dshName", request.dshName() == null ? "" : request.dshName());
        detail.put("name", request.name() == null ? "" : request.name());
        detail.put("enabled", request.enabled());
        audit(user, "DIGITAL_EMPLOYEE_SKILL_UPDATED", agentProfile + "/" + skillId, detail);
        return result;
    }

    @PostMapping("/{skillId}/reset")
    public Map<String, Object> reset(
            @PathVariable String agentProfile,
            @PathVariable String skillId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = gateway.resetSolutionSkill(
                agentProfile, skillId, user.tenantId(), user.userId());
        audit(user, "DIGITAL_EMPLOYEE_SKILL_RESET", agentProfile + "/" + skillId, Map.of());
        return result;
    }

    @DeleteMapping("/{skillId}")
    public Map<String, Object> delete(
            @PathVariable String agentProfile,
            @PathVariable String skillId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = gateway.deleteSolutionSkill(
                agentProfile, skillId, user.tenantId(), user.userId());
        audit(user, "DIGITAL_EMPLOYEE_SKILL_DELETED", agentProfile + "/" + skillId, Map.of());
        return result;
    }

    @GetMapping("/export")
    public Map<String, Object> exportSkills(
            @PathVariable String agentProfile,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return gateway.exportSolutionSkills(agentProfile, user.tenantId());
    }

    @PostMapping("/import")
    public Map<String, Object> importSkills(
            @PathVariable String agentProfile,
            @RequestBody Map<String, Object> packageBody,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = gateway.importSolutionSkills(
                agentProfile, user.tenantId(), user.userId(), packageBody);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("summary", result.get("summary"));
        detail.put("dryRun", result.get("dryRun"));
        detail.put("version", result.get("version"));
        audit(user, "DIGITAL_EMPLOYEE_SKILL_IMPORTED", agentProfile, detail);
        return result;
    }

    @GetMapping("/versions")
    public Map<String, Object> listVersions(
            @PathVariable String agentProfile,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return gateway.listSolutionSkillVersions(agentProfile, user.tenantId());
    }

    @PostMapping("/versions/{versionId}/restore")
    public Map<String, Object> restoreVersion(
            @PathVariable String agentProfile,
            @PathVariable long versionId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = gateway.restoreSolutionSkillVersion(
                agentProfile, versionId, user.tenantId(), user.userId());
        audit(user, "DIGITAL_EMPLOYEE_SKILL_VERSION_RESTORED",
                agentProfile + "/version/" + versionId,
                Map.of("restoredFrom", versionId));
        return result;
    }

    @GetMapping("/usage")
    public Map<String, Object> usage(
            @PathVariable String agentProfile,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return gateway.solutionSkillUsage(agentProfile, user.tenantId());
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以维护数字员工 Skills");
        }
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }
}
