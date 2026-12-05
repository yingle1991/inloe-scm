package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

class GatewayExceptionHandlerTest {

    private final GatewayExceptionHandler handler = new GatewayExceptionHandler();

    @Test
    void unreachableGatewayMapsTo502() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleGatewayUnreachable(new RestClientException("Connection refused"));

        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().get("error")).asInstanceOf(
                org.assertj.core.api.InstanceOfAssertFactories.MAP).containsEntry("code", "GW_UNREACHABLE");
    }

    @Test
    void upstreamErrorBodyIsPassedThrough() {
        RestClientResponseException upstream = new RestClientResponseException(
                "not found", 404, "Not Found", null,
                "{\"error\":{\"code\":\"TASK_NOT_FOUND\"}}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);

        ResponseEntity<String> response = handler.handleGatewayStatus(upstream);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).contains("TASK_NOT_FOUND");
    }
}
