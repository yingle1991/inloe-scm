package com.inloe.poc.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * 试点登录入口：表单登录 + 服务端会话 + CSRF；接口未登录返回 JSON，页面跳登录页。
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration)
            throws Exception {
        return configuration.getAuthenticationManager();
    }

    /** Bearer 令牌通过 Authorization 头显式携带，不依赖浏览器自动附带的 Cookie，因此免 CSRF。 */
    private static final RequestMatcher BEARER_REQUEST =
            request -> BearerTokenAuthenticationFilter.bearerToken(request) != null;

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            PilotAuthProperties props,
            LogoutAuditHandler logoutAuditHandler,
            ObjectProvider<AuthTokenService> tokenService) throws Exception {
        AbsoluteSessionTimeoutFilter absoluteTimeout =
                new AbsoluteSessionTimeoutFilter(Duration.ofHours(props.absoluteSessionHours()));
        BearerTokenAuthenticationFilter bearerFilter =
                new BearerTokenAuthenticationFilter(tokenService);
        http
                .csrf(csrf -> csrf
                        .ignoringRequestMatchers("/internal/**", "/api/auth/token/**", "/mcp", "/mcp/**")
                        .ignoringRequestMatchers(BEARER_REQUEST))
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
                                        + "form-action 'self'; frame-ancestors 'none'; base-uri 'self'")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login", "/actuator/health", "/health", "/error",
                                "/api/auth/csrf", "/api/auth/login", "/api/auth/token/**",
                                "/api/branding",
                                "/internal/**", "/mcp", "/mcp/**").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login")
                        .loginProcessingUrl("/login")
                        .successHandler((request, response, authentication) -> {
                            request.getSession(true).setAttribute(
                                    AbsoluteSessionTimeoutFilter.AUTHENTICATED_AT, System.currentTimeMillis());
                            response.sendRedirect(request.getContextPath() + "/");
                        })
                        .failureHandler((request, response, exception) ->
                                response.sendRedirect(request.getContextPath() + "/login?error=" + errorCode(exception)))
                        .permitAll())
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/login?logout")
                        .addLogoutHandler(logoutAuditHandler)
                        .invalidateHttpSession(true)
                        .deleteCookies("INLOE_SESSION")
                        .permitAll())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(SecurityConfig::unauthenticated)
                        .accessDeniedHandler(SecurityConfig::accessDenied))
                .addFilterAfter(absoluteTimeout, SecurityContextHolderFilter.class)
                .addFilterBefore(bearerFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static String errorCode(AuthenticationException exception) {
        if (exception instanceof LockedException) {
            return "locked";
        }
        if (exception instanceof DisabledException) {
            return "disabled";
        }
        return "bad";
    }

    private static void unauthenticated(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        if (isApi(request)) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "AUTH_REQUIRED", "请先登录");
        } else {
            response.sendRedirect(request.getContextPath() + "/login");
        }
    }

    private static void accessDenied(
            HttpServletRequest request, HttpServletResponse response,
            org.springframework.security.access.AccessDeniedException exception) throws IOException {
        if (isApi(request)) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "无权访问该资源");
        } else {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "无权访问");
        }
    }

    private static boolean isApi(HttpServletRequest request) {
        String path = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context)) {
            path = path.substring(context.length());
        }
        return path.startsWith("/api/")
                || path.startsWith("/memory/")
                || path.startsWith("/managed/")
                || path.startsWith("/packages/");
    }

    private static void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}");
    }
}
