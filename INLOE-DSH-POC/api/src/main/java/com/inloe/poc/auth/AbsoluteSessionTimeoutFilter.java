package com.inloe.poc.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 绝对会话时长：闲置超时由容器负责，这里限制会话从登录起的最大存活时间。
 */
public class AbsoluteSessionTimeoutFilter extends OncePerRequestFilter {

    public static final String AUTHENTICATED_AT = "inloe.authenticatedAt";

    private final Duration ttl;

    public AbsoluteSessionTimeoutFilter(Duration ttl) {
        this.ttl = ttl;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof PilotUserPrincipal) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                long now = System.currentTimeMillis();
                Object startedAt = session.getAttribute(AUTHENTICATED_AT);
                if (startedAt instanceof Long started) {
                    if (now - started > ttl.toMillis()) {
                        session.invalidate();
                        SecurityContextHolder.clearContext();
                    }
                } else {
                    session.setAttribute(AUTHENTICATED_AT, now);
                }
            }
        }
        chain.doFilter(request, response);
    }
}
