package org.dr.config;

import lombok.RequiredArgsConstructor;
import org.dr.util.BotTokenAuthFilter;
import org.dr.util.JwtFilter;
import org.dr.util.SecurityRateLimitFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {
    private final JwtFilter jwtFilter;
    private final BotTokenAuthFilter botTokenAuthFilter;
    private final SecurityRateLimitFilter securityRateLimitFilter;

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
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .cors(cors -> {})
            .headers(headers -> headers
                .contentTypeOptions(c -> {})
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
            )
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/health", "/", "/dashboard", "/dashboard/**", "/favicon.ico", "/api/auth/oauth-config", "/api/public/profiles/shared/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/auth/refresh", "/api/auth/google").permitAll()
                .requestMatchers("/api/bot-api/**").permitAll()
                .requestMatchers("/error", "/ws/**", "/chat", "/uploads/**").permitAll()
                .requestMatchers("/storage/v1/object/public/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/media/stream/**", "/api/media/hls/**").permitAll()
                .anyRequest().authenticated()
            )
            .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> {
                res.setStatus(401);
                res.setContentType("application/json");
                res.getWriter().write("{\"status\":\"401\",\"error\":\"UNAUTHORIZED\",\"message\":\"Unauthorized\"}");
            }))
            .addFilterBefore(securityRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(botTokenAuthFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
