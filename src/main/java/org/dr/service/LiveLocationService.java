package org.dr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.request.StartLiveLocationRequest;
import org.dr.dto.request.UpdateLiveLocationRequest;
import org.dr.dto.response.LiveLocationEvent;
import org.dr.dto.response.LiveLocationResponse;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.LiveLocationSession;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.LiveLocationStatus;
import org.dr.model.enums.MessageType;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.LiveLocationSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LiveLocationService {

    private final LiveLocationSessionRepository liveLocationRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final MessageService messageService;
    private final SimpMessagingTemplate messagingTemplate;
    private final PresenceService presenceService;
    private final FcmService fcmService;
    private final ObjectMapper objectMapper;

    @Transactional
    public LiveLocationResponse startLiveLocation(String conversationId,
                                                  String userId,
                                                  StartLiveLocationRequest request) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        ConversationMember member = requireActiveMember(conversationId, userId);
        if (!member.isCanSendMessages()) {
            throw new UnauthorizedException("You do not have permission to send messages in this conversation");
        }

        // End any previous active live location sessions by this user in this conversation
        List<LiveLocationSession> previousActive = liveLocationRepository
                .findByConversationIdAndUserIdAndStatus(conversationId, userId, LiveLocationStatus.ACTIVE);
        Instant now = Instant.now();
        for (LiveLocationSession prev : previousActive) {
            closeSession(prev, LiveLocationStatus.ENDED, now, "LIVE_LOCATION_ENDED", user);
        }

        Instant expiresAt = now.plusSeconds(request.durationSeconds());
        LiveLocationSession session = LiveLocationSession.builder()
                .conversationId(conversation.getId())
                .userId(userId)
                .latitude(request.latitude())
                .longitude(request.longitude())
                .heading(request.heading())
                .speed(request.speed())
                .label(normalizeLabel(request.label()))
                .status(LiveLocationStatus.ACTIVE)
                .startedAt(now)
                .expiresAt(expiresAt)
                .lastUpdatedAt(now)
                .build();
        session = liveLocationRepository.save(session);

        String messageContent = buildMessageContent(session);
        MessageResponse messageResponse = messageService.sendMessage(
                conversationId,
                userId,
                new SendMessageRequest(messageContent, MessageType.LIVE_LOCATION)
        );
        session.setMessageId(messageResponse.id());
        session = liveLocationRepository.save(session);

        broadcastEvent("LIVE_LOCATION_STARTED", session, user);
        notifyOfflineMembers(conversationId, user, session);

        return toResponse(session, user);
    }

    @Transactional(readOnly = true)
    public List<LiveLocationResponse> getActiveLiveLocations(String conversationId, String userId) {
        requireActiveMember(conversationId, userId);

        List<LiveLocationSession> sessions = liveLocationRepository
                .findByConversationIdAndStatusAndExpiresAtAfterOrderByStartedAtDesc(
                        conversationId, LiveLocationStatus.ACTIVE, Instant.now());
        if (sessions.isEmpty()) {
            return List.of();
        }

        List<String> userIds = sessions.stream()
                .map(LiveLocationSession::getUserId)
                .distinct()
                .toList();
        Map<String, User> usersById = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return sessions.stream()
                .map(s -> toResponse(s, usersById.get(s.getUserId())))
                .toList();
    }

    @Transactional
    public LiveLocationResponse updateLiveLocation(String conversationId,
                                                   String sessionId,
                                                   String userId,
                                                   UpdateLiveLocationRequest request) {
        requireActiveMember(conversationId, userId);

        LiveLocationSession session = liveLocationRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Live location session not found"));
        if (!conversationId.equals(session.getConversationId()) || !userId.equals(session.getUserId())) {
            throw new UnauthorizedException("You do not own this live location session");
        }

        if (session.getStatus() != LiveLocationStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.GONE, "Live location session is no longer active");
        }

        Instant now = Instant.now();
        User user = userRepository.findById(userId).orElse(null);

        if (!now.isBefore(session.getExpiresAt())) {
            closeSession(session, LiveLocationStatus.EXPIRED, session.getExpiresAt(), "LIVE_LOCATION_EXPIRED", user);
            throw new ResponseStatusException(HttpStatus.GONE, "Live location session has expired");
        }

        session.setLatitude(request.latitude());
        session.setLongitude(request.longitude());
        if (request.heading() != null) {
            session.setHeading(request.heading());
        }
        if (request.speed() != null) {
            session.setSpeed(request.speed());
        }
        if (request.label() != null) {
            session.setLabel(normalizeLabel(request.label()));
        }
        session.setLastUpdatedAt(now);
        session = liveLocationRepository.save(session);

        broadcastEvent("LIVE_LOCATION_UPDATED", session, user);
        return toResponse(session, user);
    }

    @Transactional
    public LiveLocationResponse stopLiveLocation(String conversationId, String sessionId, String userId) {
        requireActiveMember(conversationId, userId);

        LiveLocationSession session = liveLocationRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Live location session not found"));
        if (!conversationId.equals(session.getConversationId()) || !userId.equals(session.getUserId())) {
            throw new UnauthorizedException("You do not own this live location session");
        }

        User user = userRepository.findById(userId).orElse(null);
        if (session.getStatus() == LiveLocationStatus.ACTIVE) {
            Instant now = Instant.now();
            session = closeSession(session, LiveLocationStatus.ENDED, now, "LIVE_LOCATION_ENDED", user);
        }

        return toResponse(session, user);
    }

    @Scheduled(fixedDelay = 30_000L)
    @Transactional
    public void expireStaleLiveLocations() {
        Instant now = Instant.now();
        List<LiveLocationSession> expired = liveLocationRepository
                .findByStatusAndExpiresAtLessThanEqual(LiveLocationStatus.ACTIVE, now);
        if (expired.isEmpty()) {
            return;
        }

        List<String> userIds = expired.stream()
                .map(LiveLocationSession::getUserId)
                .distinct()
                .toList();
        Map<String, User> usersById = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        for (LiveLocationSession session : expired) {
            closeSession(
                    session,
                    LiveLocationStatus.EXPIRED,
                    session.getExpiresAt(),
                    "LIVE_LOCATION_EXPIRED",
                    usersById.get(session.getUserId())
            );
        }
        log.info("[LiveLocation] Expired {} stale live location session(s)", expired.size());
    }

    private LiveLocationSession closeSession(LiveLocationSession session,
                                             LiveLocationStatus newStatus,
                                             Instant endedAt,
                                             String eventType,
                                             User user) {
        session.setStatus(newStatus);
        session.setEndedAt(endedAt);
        session.setLastUpdatedAt(Instant.now());
        LiveLocationSession saved = liveLocationRepository.save(session);

        updateLinkedMessage(saved);
        broadcastEvent(eventType, saved, user);
        return saved;
    }

    private void updateLinkedMessage(LiveLocationSession session) {
        if (session.getMessageId() == null || session.getMessageId().isBlank()) {
            return;
        }
        messageRepository.findById(session.getMessageId()).ifPresent(msg -> {
            msg.setContent(buildMessageContent(session));
            Message savedMsg = messageRepository.save(msg);
            MessageResponse updatedResponse = messageService.toResponse(savedMsg);
            messagingTemplate.convertAndSend(
                    "/topic/conversations/" + session.getConversationId(),
                    updatedResponse
            );
        });
    }

    private void broadcastEvent(String eventType, LiveLocationSession session, User user) {
        LiveLocationEvent event = LiveLocationEvent.builder()
                .eventType(eventType)
                .sessionId(session.getId())
                .messageId(session.getMessageId())
                .conversationId(session.getConversationId())
                .userId(session.getUserId())
                .username(user != null ? user.getUsername() : null)
                .profileImageUrl(user != null ? user.getProfileImageUrl() : null)
                .latitude(session.getLatitude())
                .longitude(session.getLongitude())
                .heading(session.getHeading())
                .speed(session.getSpeed())
                .label(session.getLabel())
                .status(session.getStatus())
                .expiresAt(session.getExpiresAt())
                .lastUpdatedAt(session.getLastUpdatedAt())
                .build();

        messagingTemplate.convertAndSend(
                "/topic/conversations/" + session.getConversationId() + "/live-location",
                event
        );
    }

    private void notifyOfflineMembers(String conversationId, User sender, LiveLocationSession session) {
        List<ConversationMember> members =
                conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId);
        for (ConversationMember member : members) {
            if (member.getLeftAt() != null || member.getUser() == null) continue;
            String memberId = member.getUser().getId();
            if (memberId.equals(sender.getId())) continue;
            if (presenceService.isOnline(memberId)) continue;

            String fcmToken = member.getUser().getFcmToken();
            if (fcmToken != null && !fcmToken.isBlank()) {
                Map<String, String> data = new HashMap<>();
                data.put("type", "LIVE_LOCATION_STARTED");
                data.put("conversationId", conversationId);
                data.put("sessionId", session.getId());
                data.put("messageId", session.getMessageId() != null ? session.getMessageId() : "");
                data.put("fromUserId", sender.getId());
                data.put("senderName", sender.getUsername());
                if (session.getLabel() != null) {
                    data.put("label", session.getLabel());
                }
                fcmService.sendHighPriorityDataPush(fcmToken, data);
            }
        }
    }

    private String buildMessageContent(LiveLocationSession session) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", session.getId());
        payload.put("latitude", session.getLatitude());
        payload.put("longitude", session.getLongitude());
        payload.put("expiresAt", session.getExpiresAt().toString());
        payload.put("status", session.getStatus().name());
        if (session.getLabel() != null && !session.getLabel().isBlank()) {
            payload.put("label", session.getLabel());
        }
        if (session.getEndedAt() != null) {
            payload.put("endedAt", session.getEndedAt().toString());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize live location message content", e);
        }
    }

    private ConversationMember requireActiveMember(String conversationId, String userId) {
        ConversationMember member = conversationMemberRepository.findByConversationIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new UnauthorizedException("User is not a member of this conversation"));
        if (member.getLeftAt() != null) {
            throw new UnauthorizedException("User is no longer an active member of this conversation");
        }
        return member;
    }

    private String normalizeLabel(String label) {
        return (label == null || label.isBlank()) ? null : label.trim();
    }

    private LiveLocationResponse toResponse(LiveLocationSession session, User user) {
        return LiveLocationResponse.builder()
                .sessionId(session.getId())
                .messageId(session.getMessageId())
                .conversationId(session.getConversationId())
                .userId(session.getUserId())
                .username(user != null ? user.getUsername() : null)
                .profileImageUrl(user != null ? user.getProfileImageUrl() : null)
                .latitude(session.getLatitude())
                .longitude(session.getLongitude())
                .heading(session.getHeading())
                .speed(session.getSpeed())
                .label(session.getLabel())
                .status(session.getStatus())
                .startedAt(session.getStartedAt())
                .expiresAt(session.getExpiresAt())
                .lastUpdatedAt(session.getLastUpdatedAt())
                .endedAt(session.getEndedAt())
                .build();
    }
}
