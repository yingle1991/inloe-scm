package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeException;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 千帆知识库接口：查看知识库列表与知识库检索，底层调用千帆 OpenAPI。
 * 仅 ANALYST / ADMIN 可访问；AK/SK 只在服务端环境变量/Secret 中，下发给前端的只有检索结果。
 */
@RestController
@RequestMapping("/api/knowledge-bases")
public class QianfanKnowledgeController {

    private final QianfanKnowledgeService service;

    public QianfanKnowledgeController(QianfanKnowledgeService service) {
        this.service = service;
    }

    @GetMapping
    public KnowledgeBaseListResponse list(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "pageNo", defaultValue = "1") int pageNo,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize) {
        return service.list(user, projectId, pageNo, pageSize);
    }

    @PostMapping("/query")
    public QueryResponse query(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @Valid @RequestBody QueryRequest request) {
        return service.query(user, request);
    }

    @ExceptionHandler(QianfanKnowledgeException.class)
    public ResponseEntity<Map<String, Object>> knowledgeError(QianfanKnowledgeException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
