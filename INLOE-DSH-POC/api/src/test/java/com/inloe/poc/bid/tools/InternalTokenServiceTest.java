package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.config.InternalApiProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class InternalTokenServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final InternalTokenService service =
            new InternalTokenService(mapper, new InternalApiProperties("unit-test-secret", 60));

    @Test
    void mintsAndVerifiesClaims() {
        String token = service.mint("tenant_001", "project_001", "task_001", "analyst", Duration.ofMinutes(5));

        InternalTokenService.Claims claims = service.verify(token);

        assertThat(claims.tenantId()).isEqualTo("tenant_001");
        assertThat(claims.projectId()).isEqualTo("project_001");
        assertThat(claims.taskId()).isEqualTo("task_001");
        assertThat(claims.role()).isEqualTo("analyst");
        assertThat(claims.exp()).isGreaterThan(System.currentTimeMillis() / 1000);
    }

    @Test
    void rejectsMissingOrMalformedToken() {
        assertThatThrownBy(() -> service.verify(null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_MISSING));
        assertThatThrownBy(() -> service.verify("v1.abc"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_INVALID));
        assertThatThrownBy(() -> service.verify("v2.abc.def"))
                .isInstanceOf(BidToolException.class);
    }

    @Test
    void rejectsTamperedSignature() {
        String token = service.mint("tenant_001", null, "task_001", "viewer", Duration.ofMinutes(5));
        String tampered = token.substring(0, token.length() - 3) + "AAA";

        assertThatThrownBy(() -> service.verify(tampered))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_INVALID));
    }

    @Test
    void rejectsExpiredToken() {
        String token = service.mint("tenant_001", null, "task_001", "viewer", Duration.ofSeconds(-120));

        assertThatThrownBy(() -> service.verify(token))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_EXPIRED));
    }

    @Test
    void rejectsTokenSignedWithDifferentSecret() {
        InternalTokenService other =
                new InternalTokenService(mapper, new InternalApiProperties("another-secret", 60));
        String token = other.mint("tenant_001", null, "task_001", "viewer", Duration.ofMinutes(5));

        assertThatThrownBy(() -> service.verify(token))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_INVALID));
    }

    @Test
    void mintsAndVerifiesOptionalKbScopeIds() {
        String token = service.mint("tenant_001", null, "project_001", "task_ops", "viewer",
                java.util.List.of("kb-only", "kb-only"), Duration.ofMinutes(5));

        InternalTokenService.Claims claims = service.verify(token);

        assertThat(claims.kbScopeIds()).containsExactly("kb-only");
        assertThat(claims.role()).isEqualTo("viewer");
    }

    @Test
    void mintsAndVerifiesOptionalUserId() {
        String token = service.mint("tenant_001", null, "project_001", "task_ask", "viewer",
                "usr_supplier", null, Duration.ofMinutes(5));

        InternalTokenService.Claims claims = service.verify(token);

        assertThat(claims.userId()).isEqualTo("usr_supplier");
        assertThat(claims.role()).isEqualTo("viewer");
    }

    @Test
    void unscopedTokenHasEmptyKbScopeIds() {
        String token = service.mint("tenant_001", "project_001", "task_001", "analyst", Duration.ofMinutes(5));

        InternalTokenService.Claims claims = service.verify(token);

        assertThat(claims.kbScopeIds()).isEmpty();
    }
}
