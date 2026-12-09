package org.dr.ws;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active low-level {@link WebSocketSession} handles indexed by WebSocket session id,
 * authenticated user id, and JWT device session id so revoked sessions or removed group
 * members can have live sockets terminated promptly.
 */
@Component
@Slf4j
public class WebSocketSessionRegistry {

    private final Map<String, WebSocketSession> sessionsByWsId = new ConcurrentHashMap<>();
    private final Map<String, String> wsIdByDeviceSessionId = new ConcurrentHashMap<>();
    private final Map<String, String> deviceSessionIdByWsId = new ConcurrentHashMap<>();
    private final Map<String, String> userIdByWsId = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> wsIdsByUserId = new ConcurrentHashMap<>();

    public WebSocketHandlerDecoratorFactory decoratorFactory() {
        return (WebSocketHandler delegate) -> new WebSocketHandlerDecorator(delegate) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sessionsByWsId.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                unregister(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    public void bindSession(String wsSessionId, String userId, String deviceSessionId) {
        if (wsSessionId == null || wsSessionId.isBlank()) {
            return;
        }
        if (userId != null && !userId.isBlank()) {
            userIdByWsId.put(wsSessionId, userId);
            wsIdsByUserId.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(wsSessionId);
        }
        if (deviceSessionId != null && !deviceSessionId.isBlank()) {
            deviceSessionIdByWsId.put(wsSessionId, deviceSessionId);
            wsIdByDeviceSessionId.put(deviceSessionId, wsSessionId);
        }
    }

    public void closeSession(String wsSessionId, CloseStatus status) {
        if (wsSessionId == null || wsSessionId.isBlank()) {
            return;
        }
        WebSocketSession session = sessionsByWsId.get(wsSessionId);
        unregister(wsSessionId);
        closeQuietly(session, status);
    }

    public void closeByDeviceSessionId(String deviceSessionId, CloseStatus status) {
        if (deviceSessionId == null || deviceSessionId.isBlank()) {
            return;
        }
        String wsSessionId = wsIdByDeviceSessionId.remove(deviceSessionId);
        if (wsSessionId != null) {
            closeSession(wsSessionId, status);
        }
    }

    public void closeAllForUser(String userId, CloseStatus status) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        Set<String> wsIds = wsIdsByUserId.remove(userId);
        if (wsIds == null) {
            return;
        }
        for (String wsId : wsIds) {
            closeSession(wsId, status);
        }
    }

    public void unregister(String wsSessionId) {
        if (wsSessionId == null) {
            return;
        }
        sessionsByWsId.remove(wsSessionId);
        String deviceSessionId = deviceSessionIdByWsId.remove(wsSessionId);
        if (deviceSessionId != null) {
            wsIdByDeviceSessionId.remove(deviceSessionId, wsSessionId);
        }
        String userId = userIdByWsId.remove(wsSessionId);
        if (userId != null) {
            Set<String> set = wsIdsByUserId.get(userId);
            if (set != null) {
                set.remove(wsSessionId);
                if (set.isEmpty()) {
                    wsIdsByUserId.remove(userId, set);
                }
            }
        }
    }

    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        if (session == null || !session.isOpen()) {
            return;
        }
        try {
            session.close(status != null ? status : CloseStatus.POLICY_VIOLATION);
        } catch (IOException e) {
            log.debug("[WS] Error closing WebSocket session {}: {}", session.getId(), e.getMessage());
        }
    }
}
