package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 招采项目列表：供任务提交端选择项目，按登录用户的组织范围裁剪。 */
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private static final int MAX_LIMIT = 200;

    private final BidProjectRepository projects;
    private final OrgScopeService orgScope;

    public ProjectController(BidProjectRepository projects, OrgScopeService orgScope) {
        this.projects = projects;
        this.orgScope = orgScope;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "keyword", required = false) String keyword,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        int size = limit == null ? 100 : Math.min(Math.max(limit, 1), MAX_LIMIT);
        String needle = keyword == null ? "" : keyword.trim();
        if (needle.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关键词不能超过 64 个字符");
        }
        String lower = needle.toLowerCase(Locale.ROOT);
        OrgScope scope = orgScope.scopeFor(user);
        List<BidProjectSummary> rows = projects.listSummaries(user.tenantId(), scope.filter(), MAX_LIMIT);
        List<Map<String, Object>> items = new ArrayList<>();
        int matched = 0;
        for (BidProjectSummary row : rows) {
            Map<String, Object> view = row.toMap();
            if (!lower.isEmpty() && !matches(view, lower)) {
                continue;
            }
            matched++;
            if (items.size() < size) {
                items.add(view);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", matched);
        return body;
    }

    private static boolean matches(Map<String, Object> view, String lower) {
        for (String key : List.of("projectId", "name", "code", "buyer")) {
            Object value = view.get(key);
            if (value != null && String.valueOf(value).toLowerCase(Locale.ROOT).contains(lower)) {
                return true;
            }
        }
        return false;
    }
}
