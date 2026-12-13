package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.AddMembersRequest;
import org.dr.dto.request.CreateGroupConversationRequest;
import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.request.UpdateMemberPermissionsRequest;
import org.dr.dto.response.ConversationMemberResponse;
import org.dr.dto.response.ConversationResponse;
import org.dr.dto.response.MessageResponse;
import org.dr.model.User;
import org.dr.service.ConversationService;
import org.dr.service.JwtService;
import org.dr.service.MessageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.time.OffsetDateTime;

@RestController
@RequestMapping("/api/conversations")
@RequiredArgsConstructor
@Slf4j
public class ConversationController {
    private final ConversationService conversationService;
    private final MessageService messageService;

    @Autowired(required = false)
    private JwtService jwtService;

    /**
     * The conversations of the current user.
     *
     * <p>Returns a {@link Slice}: the response contains the same {@code content}
     * array as before plus {@code last}/{@code hasNext}, but the expensive
     * COUNT query is not executed any more.
     *
     * <p>Optional {@code since} (ISO-8601): only the conversations that changed
     * since that timestamp - the delta sync of the clients.
     */
    @GetMapping
    public ResponseEntity<Slice<ConversationResponse>> getConversations(
            @AuthenticationPrincipal User user,
            jakarta.servlet.http.HttpServletRequest request,
            @RequestParam(required = false) String since,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(
                conversationService.getUserConversations(
                        user.getId(), pageable, parseSince(since), extractSessionId(request)));
    }

    /**
     * Parses the optional {@code since} parameter.
     *
     * <p>The clients send an ISO-8601 timestamp with a zone
     * ({@code 2026-11-16T07:00:00.000Z}); a local timestamp without a zone is
     * accepted as well and interpreted as UTC. An unparsable value is ignored
     * (the client then simply receives the full first page).
     */
    static Instant parseSince(String since) {
        if (since == null || since.isBlank()) return null;
        String value = since.trim();
        try {
            return Instant.parse(value);
        } catch (Exception ignored) {
            // not an instant - try the other ISO-8601 shapes
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (Exception ignored) {
            // not an offset date time - try a local date time interpreted as UTC
        }
        try {
            return java.time.LocalDateTime.parse(value).toInstant(java.time.ZoneOffset.UTC);
        } catch (Exception ignored) {
            log.warn("Could not parse the 'since' parameter: {}", value);
            return null;
        }
    }

    @GetMapping("/requests")
    public ResponseEntity<Slice<ConversationResponse>> getRequests(@AuthenticationPrincipal User user,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(conversationService.getPendingRequests(user.getId(), pageable));
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<ConversationResponse> acceptRequest(@PathVariable String id,
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(conversationService.respondToRequest(id, user.getId(), true));
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<ConversationResponse> rejectRequest(@PathVariable String id,
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(conversationService.respondToRequest(id, user.getId(), false));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ConversationResponse> getConversation(@PathVariable String id,
            @AuthenticationPrincipal User user,
            jakarta.servlet.http.HttpServletRequest request) {
        return ResponseEntity.ok(conversationService.getConversation(id, user.getId(), extractSessionId(request)));
    }

    @RequestMapping(value = "/{id}/background", method = {RequestMethod.PATCH, RequestMethod.PUT})
    public ResponseEntity<ConversationResponse> updateBackgroundTemplate(@PathVariable String id,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        String template = body != null ? body.get("backgroundTemplate") : null;
        return ResponseEntity.ok(conversationService.updateBackgroundTemplate(id, user.getId(), template));
    }

    @GetMapping("/{id}/members")
    public ResponseEntity<List<ConversationMemberResponse>> getMembers(@PathVariable String id,
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(conversationService.getMembers(id, user.getId()));
    }

    @PostMapping("/{id}/members")
    public ResponseEntity<ConversationResponse> addMembers(@PathVariable String id,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody AddMembersRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(conversationService.addMembers(id, user.getId(), request));
    }

    @DeleteMapping("/{id}/members/{memberUserId}")
    public ResponseEntity<Void> removeMember(@PathVariable String id,
            @PathVariable String memberUserId,
            @AuthenticationPrincipal User user) {
        conversationService.removeMember(id, user.getId(), memberUserId);
        return ResponseEntity.noContent().build();
    }

    @RequestMapping(value = "/{id}/members/{memberUserId}/permissions", method = {RequestMethod.PATCH, RequestMethod.PUT})
    public ResponseEntity<ConversationMemberResponse> updateMemberPermissions(@PathVariable String id,
            @PathVariable String memberUserId,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody(required = false) UpdateMemberPermissionsRequest request) {
        return ResponseEntity.ok(
                conversationService.updateMemberPermissions(id, user.getId(), memberUserId, request));
    }

    @PostMapping("/private")
    public ResponseEntity<ConversationResponse> createPrivateConversation(@AuthenticationPrincipal User user,
            @Valid @RequestBody CreatePrivateConversationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(conversationService.getOrCreatePrivateConversation(user.getId(), request));
    }

    @PostMapping("/group")
    public ResponseEntity<ConversationResponse> createGroup(@AuthenticationPrincipal User user,
            @Valid @RequestBody CreateGroupConversationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(conversationService.createGroupConversation(user.getId(), request));
    }

    @GetMapping("/last/{id}/messages")
    public ResponseEntity<MessageResponse> getLastMessage(@PathVariable String id) {
        return ResponseEntity.ok(messageService.lastMessageByConversation(id));
    }

    /**
     * The messages of a conversation.
     *
     * <p>Optional {@code after} (the sequence id of the last known message):
     * returns only the messages the client missed - the delta sync. Optional
     * {@code before}: keyset pagination for "load older messages".
     */
    @GetMapping("/{id}/messages")
    public ResponseEntity<Slice<MessageResponse>> getMessages(@PathVariable String id,
            @AuthenticationPrincipal User user,
            jakarta.servlet.http.HttpServletRequest request,
            @RequestParam(required = false) String before,
            @RequestParam(required = false) Long after,
            @PageableDefault(size = 50) Pageable pageable) {
        String currentSessionId = extractSessionId(request);
        return ResponseEntity.ok(
                messageService.getConversationMessages(
                        id, user.getId(), parseSince(before), after, pageable, currentSessionId));
    }

    private String extractSessionId(jakarta.servlet.http.HttpServletRequest request) {
        if (jwtService == null || request == null) return null;
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7).trim();
        if (token.isEmpty() || !jwtService.isTokenValid(token)) return null;
        try {
            return jwtService.extractSessionId(token);
        } catch (Exception e) {
            return null;
        }
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<MessageResponse> sendMessage(@PathVariable String id, @AuthenticationPrincipal User user,
            @Valid @RequestBody SendMessageRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(messageService.sendMessage(id, user.getId(), request));
    }

    @PutMapping("/messages/{messageId}")
    public ResponseEntity<MessageResponse> editMessage(@PathVariable String messageId,
            @AuthenticationPrincipal User user, @Valid @RequestBody SendMessageRequest request) {
        return ResponseEntity.ok(messageService.editMessage(messageId, user.getId(), request));
    }

    @DeleteMapping("/messages/{messageId}")
    public ResponseEntity<Void> deleteMessage(@PathVariable String messageId, @AuthenticationPrincipal User user) {
        messageService.deleteMessage(messageId, user.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{conversationId}/messages/{messageId}/read")
    public ResponseEntity<Void> markMessageAsRead(@PathVariable String conversationId,
            @PathVariable String messageId, @AuthenticationPrincipal User user) {
        conversationService.markMessageAsRead(conversationId, messageId, user.getId());
        messageService.markMessageAsRead(messageId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{conversationId}/read-all")
    public ResponseEntity<Void> markAllMessagesAsRead(@PathVariable String conversationId,
            @AuthenticationPrincipal User user) {
        conversationService.getConversation(conversationId, user.getId());
        messageService.markAllMessagesAsRead(conversationId);
        return ResponseEntity.noContent().build();
    }
}
