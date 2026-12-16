package org.dr.util;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.model.Bot;
import org.dr.repository.BotRepository;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Authenticates external bot clients calling {@code /api/bot-api/**} via the
 * {@code X-Bot-Token} header against the {@code bots} table.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BotTokenAuthFilter extends OncePerRequestFilter {

    public static final String BOT_API_PREFIX = "/api/bot-api/";
    public static final String MEDIA_FILES_PREFIX = "/api/media/files/";
    public static final String BOT_TOKEN_HEADER = "X-Bot-Token";
    public static final String AUTHENTICATED_BOT_ATTR = "chatinlove.authenticatedBot";

    private final BotRepository botRepository;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (uri == null || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        boolean isBotApi = uri.startsWith(BOT_API_PREFIX);
        boolean isProtectedMedia = uri.startsWith(MEDIA_FILES_PREFIX);
        if (!isBotApi && !isProtectedMedia) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = request.getHeader(BOT_TOKEN_HEADER);
        if (token == null || token.isBlank()) {
            if (isBotApi) {
                writeJsonError(response, 401, "UNAUTHORIZED", "Missing X-Bot-Token header");
                return;
            }
            // Protected media supports both user JWT (JwtFilter) and bot X-Bot-Token.
            filterChain.doFilter(request, response);
            return;
        }

        String tokenHash = org.dr.service.BotService.hashToken(token.trim());
        Optional<Bot> botOpt = botRepository.findByBotTokenHashWithUser(tokenHash);
        if (botOpt.isEmpty()) {
            log.warn("[BotAuth] Rejected invalid X-Bot-Token on {}", uri);
            writeJsonError(response, 401, "UNAUTHORIZED", "Invalid bot token");
            return;
        }

        Bot bot = botOpt.get();
        if (!bot.isActive()) {
            writeJsonError(response, 403, "FORBIDDEN", "Bot is currently disabled");
            return;
        }

        request.setAttribute(AUTHENTICATED_BOT_ATTR, bot);
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                bot.getBotUser(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_BOT"))
        );
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        filterChain.doFilter(request, response);
    }

    private void writeJsonError(HttpServletResponse response, int status, String error, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"status\":\"" + status + "\",\"error\":\"" + error + "\",\"message\":\"" + message + "\"}"
        );
    }
}
