package com.inloe.poc.web;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 把网关的契约错误原样透传给调用方：状态码与错误码不再被 Spring 默认机制吞成 500。
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<String> handleGatewayStatus(RestClientResponseException e) {
        String body = e.getResponseBodyAsString();
        return ResponseEntity.status(e.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body.isBlank() ? "{\"error\":{\"code\":\"GW_UPSTREAM_ERROR\"}}" : body);
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<Map<String, Object>> handleGatewayUnreachable(RestClientException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("error", Map.of("code", "GW_UNREACHABLE", "message", String.valueOf(e.getMessage()))));
    }
}
