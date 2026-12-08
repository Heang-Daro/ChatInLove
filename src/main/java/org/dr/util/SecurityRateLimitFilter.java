package org.dr.util;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.dr.service.SocSecurityService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Edge WAF / Rate-Limiting filter executed before JWT authentication.
 * Blocks banned IPs and enforces sliding-window rate limits on auth and API endpoints.
 */
@Component
@RequiredArgsConstructor
public class SecurityRateLimitFilter extends OncePerRequestFilter {

    private final SocSecurityService socSecurityService;

    @Value("${app.security.rate-limit.login-max-attempts:5}")
    private int loginMaxAttempts = 5;

    @Value("${app.security.rate-limit.login-window-seconds:60}")
    private long loginWindowSeconds = 60L;

    @Value("${app.security.rate-limit.admin-max-requests:60}")
    private int adminMaxRequests = 60;

    @Value("${app.security.rate-limit.admin-window-seconds:60}")
    private long adminWindowSeconds = 60L;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String method = request.getMethod();

        // Always allow health probe, CORS preflight, and static dashboard shell
        if ("OPTIONS".equalsIgnoreCase(method)
                || "/health".equals(path)
                || "/".equals(path)
                || "/favicon.ico".equals(path)
                || path.startsWith("/dashboard")) {
            filterChain.doFilter(request, response);
            return;
        }

        String ip = SocSecurityService.extractClientIp(request);
        String userAgent = request.getHeader("User-Agent");

        // 1. Persisted / Auto-banned IP check
        if (socSecurityService.isIpBlocked(ip)) {
            writeJsonError(response, 403, "FORBIDDEN",
                    "Access denied by security policy", null);
            return;
        }

        // 2. Endpoint-specific sliding-window rate limits
        if ("POST".equalsIgnoreCase(method) && "/api/auth/register".equals(path)) {
            if (!socSecurityService.allowRequest("register", ip, path, userAgent,
                    5, 900L, "SPAM_REGISTRATION_BLOCKED", 10, 24)) {
                writeJsonError(response, 429, "TOO_MANY_REQUESTS",
                        "Too many registration attempts. Please try again later.", 900);
                return;
            }
        } else if ("POST".equalsIgnoreCase(method)
                && ("/api/auth/login".equals(path) || "/api/auth/google".equals(path) || "/login".equals(path))) {
            // Brute-force protection: max 5 login attempts per minute per IP
            if (!socSecurityService.allowRequest("login", ip, path, userAgent,
                    loginMaxAttempts, loginWindowSeconds, "AUTH_RATE_LIMIT_EXCEEDED", 20, 1)) {
                writeJsonError(response, 429, "TOO_MANY_REQUESTS",
                        "Too many login attempts. Please try again in 1 minute.", (int) loginWindowSeconds);
                return;
            }
        } else if (path.startsWith("/admin/") || path.equals("/admin")
                || path.startsWith("/api/admin/") || path.startsWith("/api/soc/") || path.startsWith("/api/dashboard/")) {
            // Dedicated rate limit for admin/SOC/dashboard endpoints
            if (!socSecurityService.allowRequest("admin", ip, path, userAgent,
                    adminMaxRequests, adminWindowSeconds, "ADMIN_RATE_LIMIT_EXCEEDED", 15, 1)) {
                writeJsonError(response, 429, "TOO_MANY_REQUESTS",
                        "Admin endpoint rate limit exceeded. Please slow down.", (int) adminWindowSeconds);
                return;
            }
        } else if ("POST".equalsIgnoreCase(method) && "/api/auth/refresh".equals(path)) {
            if (!socSecurityService.allowRequest("refresh", ip, path, userAgent,
                    30, 300L, "AUTH_RATE_LIMIT_EXCEEDED", 25, 1)) {
                writeJsonError(response, 429, "TOO_MANY_REQUESTS",
                        "Too many token refresh attempts. Please try again later.", 60);
                return;
            }
        } else if (path.startsWith("/api/")) {
            if (!socSecurityService.allowRequest("api", ip, path, userAgent,
                    180, 60L, "RATE_LIMIT_EXCEEDED", 25, 1)) {
                writeJsonError(response, 429, "TOO_MANY_REQUESTS",
                        "Rate limit exceeded. Please slow down.", 60);
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    private void writeJsonError(HttpServletResponse response,
                                int status,
                                String error,
                                String message,
                                Integer retryAfterSeconds) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        if (retryAfterSeconds != null) {
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        }
        response.getWriter().write(
                "{\"status\":\"" + status + "\",\"error\":\"" + error + "\",\"message\":\"" + message + "\"}"
        );
    }
}
