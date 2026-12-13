package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.request.AddMembersRequest;
import org.dr.dto.request.CreateGroupConversationRequest;
import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.UpdateMemberPermissionsRequest;
import org.dr.dto.response.ConversationMemberResponse;
import org.dr.dto.response.ConversationPermissionsResponse;
import org.dr.dto.response.ConversationResponse;
import org.dr.dto.response.MemberPermissionsResponse;
import org.dr.dto.response.MessageResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationType;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.dr.ws.WebSocketSessionRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.messaging.simp.user.SimpSession;
import org.springframework.messaging.simp.user.SimpSubscription;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.dr.model.Bot;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationType;
import org.dr.repository.BotRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;

@Service
@RequiredArgsConstructor
@Slf4j
public class ConversationService {
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final BotRepository botRepository;

    @Autowired(required = false)
    @Lazy
    private SimpUserRegistry simpUserRegistry;

    @Autowired(required = false)
    private WebSocketSessionRegistry webSocketSessionRegistry;

    @Autowired(required = false)
    @Lazy
    private org.dr.service.policy.ConversationPermissionPolicy permissionPolicy;

    /** Maximum length of the message preview that is returned with a conversation. */
    private static final int LAST_MESSAGE_PREVIEW_LENGTH = 120;

    @Transactional(readOnly = true)
    public Slice<ConversationResponse> getUserConversations(String userId, Pageable pageable,
                                                             Instant since) {
        return getUserConversations(userId, pageable, since, null);
    }

    @Transactional(readOnly = true)
    public Slice<ConversationResponse> getUserConversations(String userId, Pageable pageable,
                                                             Instant since, String viewerDeviceSessionId) {
        Slice<Conversation> conversations = (since != null)
                ? conversationRepository.findActiveConversationsForUserChangedSince(userId, since, pageable)
                : conversationRepository.findActiveConversationsForUser(userId, pageable);
        return toResponseSlice(conversations, true, userId, viewerDeviceSessionId);
    }

    @Transactional(readOnly = true)
    public Slice<ConversationResponse> getPendingRequests(String userId, Pageable pageable) {
        Slice<Conversation> conversations =
                conversationRepository.findPendingRequestsForRecipient(userId, pageable);
        return toResponseSlice(conversations, true, userId);
    }

    @Transactional
    public ConversationResponse updateBackgroundTemplate(String conversationId, String userId, String backgroundTemplate) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, userId)) {
            throw new UnauthorizedException("User is not a member of this conversation");
        }
        String normalized = (backgroundTemplate == null || backgroundTemplate.isBlank())
                ? null
                : backgroundTemplate.trim();
        conversation.setBackgroundTemplate(normalized);
        conversationRepository.save(conversation);
        return toResponses(List.of(conversation), false, userId).get(0);
    }

    @Transactional(readOnly = true)
    public ConversationResponse getConversation(String conversationId, String userId) {
        return getConversation(conversationId, userId, null);
    }

    @Transactional(readOnly = true)
    public ConversationResponse getConversation(String conversationId, String userId, String viewerDeviceSessionId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, userId)) {
            throw new UnauthorizedException("User is not a member of this conversation");
        }
        if (conversation.getStatus() == ConversationStatus.PENDING
                && !userId.equals(conversation.getRequesterId())) {
            throw new UnauthorizedException("Accept the chat request before opening this conversation");
        }
        if (conversation.getStatus() == ConversationStatus.REJECTED) {
            throw new UnauthorizedException("This chat request was rejected");
        }
        // A single conversation: the preview is not trimmed, the client may
        // want the full text of the last message.
        return toResponses(List.of(conversation), false, userId, viewerDeviceSessionId).get(0);
    }

    @Transactional
    public ConversationResponse createGroupConversation(String userId, CreateGroupConversationRequest request) {
        User creator = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Creator not found"));
        Conversation conversation = Conversation.builder()
                .type(ConversationType.GROUP)
                .name(request.name())
                .description(request.description())
                .status(ConversationStatus.ACCEPTED)
                .build();
        conversation = conversationRepository.save(conversation);
        addMember(conversation, creator, ConversationMemberRole.OWNER);

        if (request.memberIds() != null) {
            for (String memberId : request.memberIds()) {
                if (!memberId.equals(userId)) {
                    User memberUser = userRepository.findById(memberId)
                            .orElseThrow(() -> new ResourceNotFoundException("User not found: " + memberId));
                    if (memberUser.isBot()) {
                        Bot memberBot = botRepository.findByBotUserIdWithUser(memberUser.getId()).orElse(null);
                        if (permissionPolicy != null) {
                            permissionPolicy.assertBotCanJoinGroup(memberBot);
                        } else if (memberBot != null && (memberBot.isSystem() || !memberBot.isAllowGroupInvite())) {
                            throw new IllegalArgumentException("This bot cannot be added to group conversations");
                        }
                    }
                    addMember(conversation, memberUser, ConversationMemberRole.MEMBER);
                }
            }
        }
        return toResponses(List.of(conversation), false, userId).get(0);
    }

    @Transactional
    public ConversationResponse getOrCreatePrivateConversation(String userId, CreatePrivateConversationRequest request) {
        if (userId.equals(request.recipientId())) throw new IllegalArgumentException("Cannot message yourself");
        User currentUser = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        User recipientUser = userRepository.findById(request.recipientId())
                .orElseThrow(() -> new ResourceNotFoundException("Recipient not found"));

        String minId = currentUser.getId().compareTo(recipientUser.getId()) < 0 ? currentUser.getId() : recipientUser.getId();
        String maxId = currentUser.getId().compareTo(recipientUser.getId()) < 0 ? recipientUser.getId() : currentUser.getId();
        String privateKey = minId + "_" + maxId;

        boolean involvesBot = currentUser.isBot() || recipientUser.isBot();

        var existing = conversationRepository.findByPrivateKey(privateKey);
        if (existing.isPresent()) {
            Conversation conversation = existing.get();
            if (involvesBot && conversation.getStatus() != ConversationStatus.ACCEPTED) {
                conversation.setStatus(ConversationStatus.ACCEPTED);
                return toResponses(List.of(conversationRepository.save(conversation)), false).get(0);
            }
            if (conversation.getStatus() == ConversationStatus.REJECTED) {
                conversation.setStatus(ConversationStatus.PENDING);
                conversation.setRequesterId(userId);
                return toResponses(List.of(conversationRepository.save(conversation)), false).get(0);
            }
            return toResponses(List.of(conversation), false).get(0);
        }

        Conversation conversation = Conversation.builder()
                .type(ConversationType.PRIVATE)
                .privateKey(privateKey)
                .requesterId(userId)
                .status(involvesBot ? ConversationStatus.ACCEPTED : ConversationStatus.PENDING)
                .build();
        conversation = conversationRepository.save(conversation);
        addMember(conversation, currentUser, ConversationMemberRole.MEMBER);
        addMember(conversation, recipientUser, ConversationMemberRole.MEMBER);
        return toResponses(List.of(conversation), false).get(0);
    }

    @Transactional
    public ConversationResponse respondToRequest(String conversationId, String userId, boolean accept) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Chat request not found"));
        if (conversation.getType() != ConversationType.PRIVATE
                || !conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, userId)) {
            throw new UnauthorizedException("You are the recipient of this chat request");
        }
        if (userId.equals(conversation.getRequesterId())) {
            throw new UnauthorizedException("The sender cannot respond to their own chat request");
        }
        if (conversation.getStatus() != ConversationStatus.PENDING) {
            throw new IllegalArgumentException("This chat request has already been handled");
        }
        conversation.setStatus(accept ? ConversationStatus.ACCEPTED : ConversationStatus.REJECTED);
        return toResponses(List.of(conversationRepository.save(conversation)), false).get(0);
    }

    @Transactional
    public ConversationResponse addMembers(String conversationId, String actorUserId, AddMembersRequest request) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (conversation.getType() != ConversationType.GROUP) {
            throw new IllegalArgumentException("Members can only be added to group conversations");
        }

        ConversationMember actor = requireActiveMember(conversationId, actorUserId);

        if (request.userIds() != null) {
            for (String targetUserId : request.userIds()) {
                if (targetUserId == null || targetUserId.isBlank()) continue;
                User targetUser = userRepository.findById(targetUserId.trim()).orElse(null);
                if (targetUser != null && targetUser.isBot()) {
                    Bot targetBot = botRepository.findByBotUserIdWithUser(targetUser.getId()).orElse(null);
                    if (permissionPolicy != null) {
                        permissionPolicy.assertBotCanJoinGroup(targetBot);
                    } else if (targetBot != null && (targetBot.isSystem() || !targetBot.isAllowGroupInvite())) {
                        throw new IllegalArgumentException("This bot cannot be added to group conversations");
                    }
                    if (!isPrivilegedRole(actor.getRole())) {
                        throw new UnauthorizedException("Only group owners or admins can add a bot to a group");
                    }
                }
            }
        }

        if (!isPrivilegedRole(actor.getRole()) && !actor.isCanAddMembers()) {
            throw new UnauthorizedException("You do not have permission to add members");
        }

        ConversationMemberRole targetRole = request.role() != null ? request.role() : ConversationMemberRole.MEMBER;
        if (targetRole == ConversationMemberRole.OWNER) {
            throw new UnauthorizedException("Cannot assign OWNER role when adding members");
        }
        if (targetRole == ConversationMemberRole.ADMIN && !isPrivilegedRole(actor.getRole())) {
            throw new UnauthorizedException("Only group owners or admins can add members as ADMIN");
        }

        for (String targetUserId : request.userIds()) {
            if (targetUserId == null || targetUserId.isBlank()) continue;
            User targetUser = userRepository.findById(targetUserId.trim())
                    .orElseThrow(() -> new ResourceNotFoundException("User not found: " + targetUserId));

            var existingOpt = conversationMemberRepository.findByConversationIdAndUserId(conversationId, targetUser.getId());
            if (existingOpt.isPresent()) {
                ConversationMember existing = existingOpt.get();
                if (existing.getLeftAt() == null) {
                    continue; // already an active member
                }
                existing.setLeftAt(null);
                existing.setJoinedAt(Instant.now());
                existing.setRole(targetRole);
                existing.applyDefaultPermissionsForRole(targetRole);
                applyPermissionOverrides(existing, request.permissions());
                conversationMemberRepository.save(existing);
            } else {
                ConversationMember member = ConversationMember.builder()
                        .conversation(conversation)
                        .user(targetUser)
                        .role(targetRole)
                        .joinedAt(Instant.now())
                        .build();
                member.applyDefaultPermissionsForRole(targetRole);
                applyPermissionOverrides(member, request.permissions());
                conversationMemberRepository.save(member);
            }
        }

        return toResponses(List.of(conversation), false).get(0);
    }

    @Transactional
    public void removeMember(String conversationId, String actorUserId, String targetUserId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (conversation.getType() != ConversationType.GROUP) {
            throw new IllegalArgumentException("Members can only be removed from group conversations");
        }

        ConversationMember actor = requireActiveMember(conversationId, actorUserId);
        ConversationMember target = requireActiveMember(conversationId, targetUserId);

        boolean isSelf = actorUserId.equals(targetUserId);
        if (!isSelf) {
            if (!isPrivilegedRole(actor.getRole()) && !actor.isCanRemoveMembers()) {
                throw new UnauthorizedException("You do not have permission to remove members");
            }
            if (target.getRole() == ConversationMemberRole.OWNER && actor.getRole() != ConversationMemberRole.OWNER) {
                throw new UnauthorizedException("Only an owner can remove another owner");
            }
        }

        target.setLeftAt(Instant.now());
        conversationMemberRepository.save(target);
        disconnectConversationSubscribersAfterCommit(targetUserId, conversationId);
    }

    private void disconnectConversationSubscribersAfterCommit(String userId, String conversationId) {
        Runnable action = () -> {
            if (simpUserRegistry == null || webSocketSessionRegistry == null) {
                return;
            }
            SimpUser simpUser = simpUserRegistry.getUser(userId);
            if (simpUser == null) {
                return;
            }
            String topicPrefix = "/topic/conversations/" + conversationId;
            for (SimpSession wsSession : simpUser.getSessions()) {
                boolean subscribedToLeftConv = false;
                for (SimpSubscription sub : wsSession.getSubscriptions()) {
                    String dest = sub.getDestination();
                    if (dest != null && (dest.equals(topicPrefix) || dest.startsWith(topicPrefix + "/"))) {
                        subscribedToLeftConv = true;
                        break;
                    }
                }
                if (subscribedToLeftConv) {
                    webSocketSessionRegistry.closeSession(wsSession.getId(), CloseStatus.POLICY_VIOLATION);
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    @Transactional
    public ConversationMemberResponse updateMemberPermissions(String conversationId,
                                                            String actorUserId,
                                                            String targetUserId,
                                                            UpdateMemberPermissionsRequest request) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (conversation.getType() != ConversationType.GROUP) {
            throw new IllegalArgumentException("Member permissions are only supported in group conversations");
        }

        ConversationMember actor = requireActiveMember(conversationId, actorUserId);
        if (!isPrivilegedRole(actor.getRole())) {
            throw new UnauthorizedException("Only group owners or admins can update member permissions");
        }

        ConversationMember target = requireActiveMember(conversationId, targetUserId);
        if (target.getRole() == ConversationMemberRole.OWNER && actor.getRole() != ConversationMemberRole.OWNER) {
            throw new UnauthorizedException("Only an owner can modify an owner's permissions");
        }

        if (request != null) {
            if (request.role() != null && request.role() != target.getRole()) {
                if (request.role() == ConversationMemberRole.OWNER && actor.getRole() != ConversationMemberRole.OWNER) {
                    throw new UnauthorizedException("Only an owner can promote another member to OWNER");
                }
                target.setRole(request.role());
                target.applyDefaultPermissionsForRole(request.role());
            }
            applyPermissionOverrides(target, request);
        }

        ConversationMember saved = conversationMemberRepository.save(target);
        return toMemberResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<ConversationMemberResponse> getMembers(String conversationId, String actorUserId) {
        requireActiveMember(conversationId, actorUserId);
        return conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId)
                .stream()
                .map(this::toMemberResponse)
                .collect(Collectors.toList());
    }

    private ConversationMember requireActiveMember(String conversationId, String userId) {
        ConversationMember member = conversationMemberRepository.findByConversationIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new UnauthorizedException("User is not a member of this conversation"));
        if (member.getLeftAt() != null) {
            throw new UnauthorizedException("User is no longer an active member of this conversation");
        }
        return member;
    }

    private boolean isPrivilegedRole(ConversationMemberRole role) {
        return role == ConversationMemberRole.OWNER || role == ConversationMemberRole.ADMIN;
    }

    private void applyPermissionOverrides(ConversationMember member, UpdateMemberPermissionsRequest req) {
        if (req == null) return;
        if (req.canSendMessages() != null) member.setCanSendMessages(req.canSendMessages());
        if (req.canSendMedia() != null) member.setCanSendMedia(req.canSendMedia());
        if (req.canAddMembers() != null) member.setCanAddMembers(req.canAddMembers());
        if (req.canRemoveMembers() != null) member.setCanRemoveMembers(req.canRemoveMembers());
        if (req.canEditGroupInfo() != null) member.setCanEditGroupInfo(req.canEditGroupInfo());
        if (req.canStartCalls() != null) member.setCanStartCalls(req.canStartCalls());
    }

    @Transactional
    private void addMember(Conversation conversation, User user, ConversationMemberRole role) {
        ConversationMember member = ConversationMember.builder()
                .conversation(conversation)
                .user(user)
                .role(role)
                .joinedAt(Instant.now())
                .build();
        member.applyDefaultPermissionsForRole(role);
        conversationMemberRepository.save(member);
    }

    @Transactional
    public void markMessageAsRead(String conversationId, String messageId, String userId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (conversation.getStatus() != ConversationStatus.ACCEPTED
                && conversation.getStatus() != null) {
            throw new UnauthorizedException("Accept the chat request before reading messages");
        }
        ConversationMember member = conversationMemberRepository.findByConversationIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new UnauthorizedException("User is not a member of this conversation"));
        member.setLastReadMessageId(messageId);
        conversationMemberRepository.save(member);
    }

    // ---------------------------------------------------------------------------
    // Mapping
    // ---------------------------------------------------------------------------

    /** Keeps the {@code hasNext} flag of the source slice. */
    private Slice<ConversationResponse> toResponseSlice(Slice<Conversation> conversations,
                                                        boolean trimPreview,
                                                        String viewerUserId) {
        return toResponseSlice(conversations, trimPreview, viewerUserId, null);
    }

    private Slice<ConversationResponse> toResponseSlice(Slice<Conversation> conversations,
                                                        boolean trimPreview,
                                                        String viewerUserId,
                                                        String viewerDeviceSessionId) {
        List<ConversationResponse> responses = toResponses(
                conversations.getContent(), trimPreview, viewerUserId, viewerDeviceSessionId);
        return new SliceImpl<>(responses, conversations.getPageable(), conversations.hasNext());
    }

    private List<ConversationResponse> toResponses(List<Conversation> conversations,
                                                   boolean trimPreview,
                                                   String viewerUserId) {
        return toResponses(conversations, trimPreview, viewerUserId, null);
    }

    private List<ConversationResponse> toResponses(List<Conversation> conversations, boolean trimPreview) {
        return toResponses(conversations, trimPreview, null);
    }

    /**
     * Maps a whole page of conversations with a constant number of queries.
     *
     * <p>Before this was one query per conversation for the members, one
     * query per member for the user and one query per conversation for the
     * last message - roughly 140 statements for a page of 20 conversations.
     * Now it is 3-4 statements in total (conversations, members, bots, last messages).
     *
     * @param trimPreview shorten the content of the last message (the chat list
     *                    only needs a preview)
     */
    private List<ConversationResponse> toResponses(List<Conversation> conversations,
                                                   boolean trimPreview,
                                                   String viewerUserId,
                                                   String viewerDeviceSessionId) {
        if (conversations == null || conversations.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> conversationIds = conversations.stream()
                .map(Conversation::getId)
                .collect(Collectors.toList());

        // 1 query for every member of every conversation (user included).
        Map<String, List<ConversationMemberResponse>> membersByConversation = new LinkedHashMap<>();
        Map<String, List<ConversationMember>> rawMembersByConversation = new LinkedHashMap<>();
        List<String> botUserIds = new ArrayList<>();
        for (ConversationMember member :
                conversationMemberRepository.findActiveMembersWithUser(conversationIds)) {
            String convId = member.getConversation().getId();
            membersByConversation
                    .computeIfAbsent(convId, key -> new ArrayList<>())
                    .add(toMemberResponse(member));
            rawMembersByConversation
                    .computeIfAbsent(convId, key -> new ArrayList<>())
                    .add(member);
            if (member.getUser() != null && member.getUser().isBot()) {
                botUserIds.add(member.getUser().getId());
            }
        }

        Map<String, Bot> botsByBotUserId = new LinkedHashMap<>();
        if (!botUserIds.isEmpty()) {
            for (Bot b : botRepository.findByBotUserIdInWithUser(botUserIds)) {
                if (b.getBotUser() != null) {
                    botsByBotUserId.put(b.getBotUser().getId(), b);
                }
            }
        }

        // 1 query for the last message of every conversation.
        Map<String, MessageResponse> lastMessageByConversation = new LinkedHashMap<>();
        for (Message message : messageRepository.findLastMessagesOfConversations(conversationIds)) {
            if (viewerDeviceSessionId != null && !viewerDeviceSessionId.isBlank()
                    && message.getMetadata() != null
                    && viewerDeviceSessionId.equals(message.getMetadata().get("excludeDeviceSessionId"))) {
                continue;
            }
            lastMessageByConversation.putIfAbsent(
                    message.getConversation().getId(),
                    toMessageResponse(message, trimPreview));
        }

        return conversations.stream()
                .map(conversation -> ConversationResponse.builder()
                        .id(conversation.getId())
                        .type(conversation.getType())
                        .name(conversation.getName())
                        .description(conversation.getDescription())
                        .createdAt(conversation.getCreatedAt())
                        .lastMessageAt(conversation.getLastMessageAt())
                        .members(membersByConversation.getOrDefault(conversation.getId(), Collections.emptyList()))
                        .lastMessage(lastMessageByConversation.get(conversation.getId()))
                        .status(conversation.getStatus() == null
                                ? ConversationStatus.ACCEPTED
                                : conversation.getStatus())
                        .requesterId(conversation.getRequesterId())
                        .backgroundTemplate(conversation.getBackgroundTemplate())
                        .permissions(computeEffectivePermissions(
                                conversation,
                                rawMembersByConversation.getOrDefault(conversation.getId(), Collections.emptyList()),
                                botsByBotUserId,
                                viewerUserId))
                        .build())
                .collect(Collectors.toList());
    }

    private ConversationPermissionsResponse computeEffectivePermissions(
            Conversation conversation,
            List<ConversationMember> members,
            Map<String, Bot> botsByBotUserId,
            String viewerUserId) {
        if (permissionPolicy != null) {
            return permissionPolicy.evaluatePermissions(conversation, members, botsByBotUserId, viewerUserId);
        }
        return ConversationPermissionsResponse.builder()
                .canSendMessages(true)
                .canSendFiles(true)
                .canSendVoice(true)
                .canStartCalls(true)
                .isBotConversation(false)
                .build();
    }

    private ConversationMemberResponse toMemberResponse(ConversationMember member) {
        return ConversationMemberResponse.builder()
                .userId(member.getUser().getId())
                .username(member.getUser().getUsername())
                .role(member.getRole())
                .joinedAt(member.getJoinedAt())
                .leftAt(member.getLeftAt())
                .profileImageUrl(member.getUser().getProfileImageUrl())
                .isBot(member.getUser().isBot())
                .permissions(MemberPermissionsResponse.builder()
                        .canSendMessages(member.isCanSendMessages())
                        .canSendMedia(member.isCanSendMedia())
                        .canAddMembers(member.isCanAddMembers())
                        .canRemoveMembers(member.isCanRemoveMembers())
                        .canEditGroupInfo(member.isCanEditGroupInfo())
                        .canStartCalls(member.isCanStartCalls())
                        .build())
                .build();
    }

    private MessageResponse toMessageResponse(Message message, boolean trimContent) {
        String content = message.getContent();
        if (trimContent && !message.isEncrypted() && content != null && content.length() > LAST_MESSAGE_PREVIEW_LENGTH) {
            content = content.substring(0, LAST_MESSAGE_PREVIEW_LENGTH - 3) + "...";
        }
        return MessageResponse.builder()
                .id(message.getId())
                .content(content)
                .senderId(message.getSender().getId())
                .senderUsername(message.getSender().getUsername())
                .conversationId(message.getConversation().getId())
                .type(message.getType())
                .isRead(message.isRead())
                .createdAt(message.getCreatedAt())
                .sequenceId(message.getSequenceId())
                .isEncrypted(message.isEncrypted())
                .encryptionAlgorithm(message.getEncryptionAlgorithm())
                .senderKeyVersion(message.getSenderKeyVersion())
                .encryptionIv(message.getEncryptionIv())
                .metadata(message.getMetadata())
                .build();
    }
}
