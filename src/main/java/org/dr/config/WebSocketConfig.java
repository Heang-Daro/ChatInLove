package org.dr.config;

import lombok.RequiredArgsConstructor;
import org.dr.ws.JwtChannelInterceptor;
import org.dr.ws.WebSocketSessionRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

import java.util.Arrays;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtChannelInterceptor jwtChannelInterceptor;
    private final WebSocketSessionRegistry webSocketSessionRegistry;

    @Value("${app.security.cors-allowed-origins:https://api.in-love.workers.dev,https://api.bot-3cc.workers.dev,https://chartinlovebackend.onrender.com,http://localhost:2026,http://localhost:3000,http://localhost:5173,http://127.0.0.1:2026,http://127.0.0.1:5173}")
    private String allowedOrigins;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // The simple broker needs a TaskScheduler whenever heartbeats are configured
        ThreadPoolTaskScheduler heartbeatScheduler = new ThreadPoolTaskScheduler();
        heartbeatScheduler.setPoolSize(1);
        heartbeatScheduler.setThreadNamePrefix("ws-heartbeat-");
        heartbeatScheduler.initialize();

        // "/queue" (not "/user/queue"): Spring rewrites /user/queue/x to /queue/x-user<session>
        // 5s heartbeat ensures killed/backgrounded mobile sockets are marked offline promptly.
        config.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{5_000, 5_000})
                .setTaskScheduler(heartbeatScheduler);

        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = Arrays.stream((allowedOrigins == null ? "" : allowedOrigins).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !"*".equals(s))
                .toArray(String[]::new);
        registry.addEndpoint("/chat")
                .setAllowedOrigins(origins);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registry) {
        // Support up to 64 KB E2EE media JSON envelopes plus STOMP frame headers
        registry.setMessageSizeLimit(128 * 1024);
        registry.setSendBufferSizeLimit(512 * 1024);
        registry.addDecoratorFactory(webSocketSessionRegistry.decoratorFactory());
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(jwtChannelInterceptor);
    }
}