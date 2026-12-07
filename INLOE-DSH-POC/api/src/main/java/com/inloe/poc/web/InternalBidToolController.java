package com.inloe.poc.web;

import com.inloe.poc.bid.tools.BidToolDispatcher;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部招采工具通道：供 DSH 网关调用，仅内网可达。
 * 身份来自 Authorization: Bearer &lt;任务级 HMAC 令牌&gt;，不依赖会话与租户头。
 */
@RestController
@RequestMapping("/internal/bid/tools")
public class InternalBidToolController {

    private final BidToolDispatcher dispatcher;

    public InternalBidToolController(BidToolDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @GetMapping("/schema")
    public Map<String, Object> schema(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return dispatcher.schema(authorization);
    }

    @PostMapping("/{toolName}")
    public Map<String, Object> invoke(
            @PathVariable String toolName,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) InvokeRequest request) {
        return dispatcher.invoke(authorization, toolName, request == null ? null : request.params());
    }

    public record InvokeRequest(Map<String, Object> params) {
    }

    @ExceptionHandler(BidToolException.class)
    public ResponseEntity<Map<String, Object>> toolError(BidToolException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
