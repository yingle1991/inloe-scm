package com.inloe.poc.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 插件等本机调用方使用 Authorization: Bearer 访问业务 API。
 * 令牌由 AuthTokenService 校验并加载最新的 sys_user 主体；不带 Bearer 头时保持原有会话认证行为。
 */
public class BearerTokenAuthenticationFilter extends OncePerRequestFilter {

    private final ObjectProvider<AuthTokenService> tokenService;

    public BearerTokenAuthenticationFilter(ObjectProvider<AuthTokenService> tokenService) {
        this.tokenService = tokenService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = bearerToken(request);
        if (token == null || isInternalRequest(request) || isMcpRequest(request)) {
            chain.doFilter(request, response);
            return;
        }
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        if (existing != null && existing.isAuthenticated()
                && !(existing instanceof AnonymousAuthenticationToken)) {
            chain.doFilter(request, response);
            return;
        }
        AuthTokenService service = tokenService.getIfAvailable();
        if (service == null) {
            chain.doFilter(request, response);
            return;
        }
        try {
            AuthTokenService.TokenAuth auth = service.authenticate(token);
            PilotUserPrincipal principal = auth.principal();
            UsernamePasswordAuthenticationToken authentication =
                    UsernamePasswordAuthenticationToken.authenticated(
                            principal, null, principal.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            request.setAttribute("inloe.token.permissions", auth.permissions());
        } catch (TokenLoginException e) {
            SecurityContextHolder.clearContext();
            writeError(response, e.status(), e.code(), e.getMessage());
            return;
        }
        chain.doFilter(request, response);
    }

    /** 公开公示资讯 MCP 使用独立 Bearer 令牌，由 /mcp 控制器校验，不按登录令牌处理。 */
    private static boolean isMcpRequest(HttpServletRequest request) {
        String path = normalizedPath(request);
        return path.equals("/mcp") || path.startsWith("/mcp/");
    }

    /** 内部调用使用独立 HMAC 任务令牌，由 /internal/** 控制器自行验签，不能按登录令牌处理。 */
    private static boolean isInternalRequest(HttpServletRequest request) {
        String path = normalizedPath(request);
        return path.equals("/internal") || path.startsWith("/internal/");
    }

    private static String normalizedPath(HttpServletRequest request) {
        String path = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context)) {
            path = path.substring(context.length());
        }
        return path;
    }

    static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || header.length() <= 7
                || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(
                "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}");
    }
}
