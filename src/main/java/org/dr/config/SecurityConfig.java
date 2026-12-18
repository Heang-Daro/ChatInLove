package org.dr.config;

import lombok.RequiredArgsConstructor;
import org.dr.model.User;
import org.dr.service.SocSecurityService;
import org.dr.util.BotTokenAuthFilter;
import org.dr.util.JwtFilter;
import org.dr.util.SecurityRateLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; " +
            "script-src 'self' https://accounts.google.com; " +
            "style-src 'self' 'unsafe-inline' https://accounts.google.com; " +
            "img-src 'self' data: https:; " +
            "font-src 'self' data:; " +
            "connect-src 'self' https://accounts.google.com wss: ws:; " +
            "frame-src https://accounts.google.com; " +
            "frame-ancestors 'none'; " +
            "base-uri 'self'; " +
            "form-action 'self'; " +
            "object-src 'none'";

    private final JwtFilter jwtFilter;
    private final BotTokenAuthFilter botTokenAuthFilter;
    private final SecurityRateLimitFilter securityRateLimitFilter;
    private final SocSecurityService socSecurityService;

    @Value("${app.security.admin-allowed-origins:https://api.in-love.workers.dev,https://chartinlovebackend.onrender.com,http://localhost:2026,http://127.0.0.1:2026}")
    private String adminAllowedOrigins;

    @Value("${app.security.cors-allowed-origins:https://api.in-love.workers.dev,https://api.bot-3cc.workers.dev,https://chartinlovebackend.onrender.com,http://localhost:2026,http://localhost:3000,http://localhost:5173,http://127.0.0.1:2026,http://127.0.0.1:5173}")
    private String apiAllowedOrigins;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public FilterRegistrationBean<SecurityRateLimitFilter> disableRateLimitAutoRegistration(
            SecurityRateLimitFilter filter) {
        FilterRegistrationBean<SecurityRateLimitFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public FilterRegistrationBean<BotTokenAuthFilter> disableBotTokenAutoRegistration(
            BotTokenAuthFilter filter) {
        FilterRegistrationBean<BotTokenAuthFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public FilterRegistrationBean<JwtFilter> disableJwtFilterAutoRegistration(JwtFilter filter) {
        FilterRegistrationBean<JwtFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();

        // 1. Strict CORS policy for Admin / SOC / Dashboard endpoints (wildcard "*" is explicitly rejected)
        List<String> adminOrigins = parseOrigins(adminAllowedOrigins, true);
        CorsConfiguration adminCors = new CorsConfiguration();
        adminCors.setAllowedOrigins(adminOrigins);
        adminCors.setAllowedMethods(List.of("GET", "POST", "DELETE", "OPTIONS"));
        adminCors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        adminCors.setExposedHeaders(List.of("Content-Disposition"));
        adminCors.setAllowCredentials(false);
        adminCors.setMaxAge(3600L);

        source.registerCorsConfiguration("/admin/**", adminCors);
        source.registerCorsConfiguration("/api/admin/**", adminCors);
        source.registerCorsConfiguration("/api/dashboard/**", adminCors);
        source.registerCorsConfiguration("/api/soc/**", adminCors);

        // 2. Explicit frontend origin allowlist for user-facing APIs
        List<String> appOrigins = parseOrigins(apiAllowedOrigins, true);
        CorsConfiguration apiCors = new CorsConfiguration();
        apiCors.setAllowedOrigins(appOrigins);
        apiCors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        apiCors.setAllowedHeaders(List.of(
                "Authorization", "Content-Type", "Accept", "X-Device-Id",
                "X-Device-Name", "X-Device-Type", "X-Device-Latitude", "X-Device-Longitude",
                "X-Device-City", "X-Device-Country", "X-Latitude", "X-Longitude", "X-City", "X-Country",
                "Range", "Upload-Offset"
        ));
        apiCors.setExposedHeaders(List.of(
                "Content-Disposition", "Content-Range", "Accept-Ranges", "Content-Length", "Upload-Offset"
        ));
        apiCors.setAllowCredentials(false);
        apiCors.setMaxAge(3600L);

        source.registerCorsConfiguration("/api/**", apiCors);
        source.registerCorsConfiguration("/storage/**", apiCors);
        source.registerCorsConfiguration("/uploads/**", apiCors);
        return source;
    }

    private static List<String> parseOrigins(String raw, boolean rejectWildcard) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .filter(s -> !rejectWildcard || !"*".equals(s))
                .toList();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .headers(headers -> headers
                .contentTypeOptions(c -> {})
                .frameOptions(frame -> frame.deny())
                .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                .httpStrictTransportSecurity(hsts -> hsts
                    .includeSubDomains(true)
                    .maxAgeInSeconds(31_536_000L)
                    .requestMatcher(AnyRequestMatcher.INSTANCE)
                )
                .referrerPolicy(r -> r.policy(
                    ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
            )
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/health", "/", "/dashboard", "/dashboard/**", "/favicon.ico", "/api/auth/oauth-config", "/api/public/profiles/shared/**", "/api/integrations/github/callback").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/auth/refresh", "/api/auth/google").permitAll()
                .requestMatchers("/api/bot-api/**").permitAll()
                .requestMatchers("/api/code-bridge/**").permitAll()
                .requestMatchers("/error", "/ws/**", "/chat", "/uploads/**").permitAll()
                .requestMatchers("/storage/v1/object/public/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/media/stream/**", "/api/media/hls/**").permitAll()
                .requestMatchers("/admin/**", "/api/admin/**", "/api/dashboard/**", "/api/soc/**").hasRole("ADMIN")
                .anyRequest().authenticated()
            )
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> {
                    res.setStatus(401);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"status\":\"401\",\"error\":\"UNAUTHORIZED\",\"message\":\"Unauthorized\"}");
                })
                .accessDeniedHandler((req, res, ex) -> {
                    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                    User principal = (auth != null && auth.getPrincipal() instanceof User u) ? u : null;
                    socSecurityService.recordUnauthorizedAdminAccess(principal, req);
                    res.setStatus(403);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"status\":\"403\",\"error\":\"FORBIDDEN\",\"message\":\"Admin role required\"}");
                })
            )
            .addFilterBefore(securityRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(botTokenAuthFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
