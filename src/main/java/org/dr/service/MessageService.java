package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.bot.BotIncomingMessageEvent;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.ConversationResponse;
import org.dr.dto.response.MessageReactionResponse;
import org.dr.dto.response.MessageResponse;
import org.dr.dto.response.ReplyToMessageSummary;
import org.dr.exception.BotE2eeUnsupportedException;
import org.dr.exception.E2eeRequiredException;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.Message;
import org.dr.model.User;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.MessageType;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.MediaObjectRepository;
import org.dr.repository.MessageReactionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Slf4j
public class MessageService {
    private static final Pattern PROTECTED_MEDIA_PATH_PATTERN =
            Pattern.compile("/api/media/files/([a-zA-Z0-9_-]{16,64})");
    private static final Pattern MENTION_TOKEN_PATTERN =
            Pattern.compile("@([a-zA-Z0-9_.-]+)");

    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationService conversationService;
    private final ConversationMemberRepository conversationMemberRepository;
    private final UserRepository userRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final StorageUrlService storageUrlService;
    private final PresenceService presenceService;
    private final FcmService fcmService;
    private final ApplicationEventPublisher eventPublisher;
    private final MediaObjectRepository mediaObjectRepository;

    @Autowired(required = false)
    private UserBlockService userBlockService;

    @Autowired(required = false)
    private MessageReactionRepository messageReactionRepository;

    @Autowired(required = false)
    private org.dr.service.policy.ConversationPermissionPolicy permissionPolicy;

    @Value("${app.e2ee.enforce:false}")
    private boolean e2eeEnforce = false;

    @Value("${app.e2ee.allowed-algorithms:X25519-AES-GCM}")
    private String allowedAlgorithmsRaw = "X25519-AES-GCM";

    @Autowired
    public MessageService(MessageRepository messageRepository,
                          ConversationRepository conversationRepository,
                          ConversationService conversationService,
                          ConversationMemberRepository conversationMemberRepository,
                          UserRepository userRepository,
                          SimpMessagingTemplate messagingTemplate,
                          StorageUrlService storageUrlService,
                          PresenceService presenceService,
                          FcmService fcmService,
                          ApplicationEventPublisher eventPublisher,
                          MediaObjectRepository mediaObjectRepository) {
        this.messageRepository = messageRepository;
        this.conversationRepository = conversationRepository;
        this.conversationService = conversationService;
        this.conversationMemberRepository = conversationMemberRepository;
        this.userRepository = userRepository;
        this.messagingTemplate = messagingTemplate;
        this.storageUrlService = storageUrlService;
        this.presenceService = presenceService;
        this.fcmService = fcmService;
        this.eventPublisher = eventPublisher;
        this.mediaObjectRepository = mediaObjectRepository;
    }

    /** Backwards-compatible constructor for tests instantiating MessageService manually. */
    public MessageService(MessageRepository messageRepository,
                          ConversationRepository conversationRepository,
                          ConversationService conversationService,
                          ConversationMemberRepository conversationMemberRepository,
                          UserRepository userRepository,
                          SimpMessagingTemplate messagingTemplate,
                          StorageUrlService storageUrlService,
                          PresenceService presenceService,
                          FcmService fcmService,
                          ApplicationEventPublisher eventPublisher) {
        this(messageRepository, conversationRepository, conversationService,
                conversationMemberRepository, userRepository, messagingTemplate,
                storageUrlService, presenceService, fcmService, eventPublisher, null);
    }

    @Transactional
    public MessageResponse sendMessage(String conversationId, String senderId, SendMessageRequest request) {
        return sendMessageInternal(conversationId, senderId, request, null);
    }

    private MessageResponse sendMessageInternal(String conversationId,
                                                String senderId,
                                                SendMessageRequest request,
                                                String excludedDeviceSessionId) {
        User sender = userRepository.findById(senderId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));

        var memberOpt = conversationMemberRepository.findByConversationIdAndUserId(conversationId, senderId);
        if (memberOpt.isEmpty() || memberOpt.get().getLeftAt() != null) {
            throw new UnauthorizedException("User is not an active member of this conversation");
        }

        ConversationMember senderMember = memberOpt.get();
        if (!senderMember.isCanSendMessages()) {
            throw new UnauthorizedException("You do not have permission to send messages in this conversation");
        }

        if (conversation.getStatus() == ConversationStatus.REJECTED) {
            throw new UnauthorizedException("This chat request was rejected");
        }
        if (conversation.getStatus() == ConversationStatus.PENDING) {
            if (!senderId.equals(conversation.getRequesterId())) {
                throw new UnauthorizedException("Accept the chat request before sending a message");
            }
            if (messageRepository.findFirstByConversationIdOrderByCreatedAtDesc(conversationId).isPresent()) {
                throw new UnauthorizedException("Only one message can be sent with a chat request");
            }
        }

        // Block check in private conversation
        if (conversation.getType() == ConversationType.PRIVATE && userBlockService != null) {
            String otherUserId = conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId)
                    .stream()
                    .map(m -> m.getUser().getId())
                    .filter(id -> !id.equals(senderId))
                    .findFirst()
                    .orElse(null);
            if (otherUserId != null && userBlockService.isBlocked(senderId, otherUserId)) {
                throw new UnauthorizedException("Cannot send message: User is blocked");
            }
        }

        MessageType msgType = request.messageType() != null ? request.messageType() : MessageType.TEXT;
        boolean encrypted = Boolean.TRUE.equals(request.isEncrypted());

        // The active members are loaded with their user in ONE query (no N+1).
        List<ConversationMember> members =
                conversationMemberRepository.findActiveMembersWithUserOfConversation(conversationId);

        if (permissionPolicy != null) {
            permissionPolicy.assertCanSendMessage(conversation, senderMember, msgType, members);
        }

        boolean isPrivateBotChat = conversation.getType() == ConversationType.PRIVATE && members.stream()
                .anyMatch(m -> m.getLeftAt() == null && m.getUser() != null && m.getUser().isBot());
        if (isPrivateBotChat && encrypted) {
            throw new BotE2eeUnsupportedException("Private bot chats do not support end-to-end encryption. Send messages in plaintext.");
        }

        enforceE2eeIfRequired(conversation, sender, members, msgType, request);

        // Skip URL-format rewriting / SSRF / /files/ path sanitizer whenever isEncrypted = true
        String storedContent = encrypted ? request.content() : storageUrlService.toAbsoluteUrl(request.content());
        Map<String, Object> metadata = buildMessageMetadata(request);
        List<String> mentionedUserIds = resolveMentionedUserIds(request, encrypted, members);
        if (!mentionedUserIds.isEmpty()) {
            if (metadata == null) {
                metadata = new LinkedHashMap<>();
            }
            metadata.put("mentionedUserIds", mentionedUserIds);
        }
        bindReferencedMediaObjectConversation(storedContent, metadata, senderId, conversationId);
        Message message = Message.builder()
                .conversation(conversation)
                .sender(sender)
                .type(msgType)
                .content(storedContent)
                .isEncrypted(encrypted)
                .encryptionAlgorithm(encrypted ? request.encryptionAlgorithm() : null)
                .senderKeyVersion(encrypted ? request.senderKeyVersion() : null)
                .encryptionIv(encrypted ? request.encryptionIv() : null)
                .metadata(metadata)
                .build();
        message = messageRepository.save(message);
        MessageResponse response = toResponse(message);

        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, response);
        for (var member : members) {
            if (member.getLeftAt() == null && member.getUser() != null) {
                String memberId = member.getUser().getId();
                boolean isGroupHumanMention = conversation.getType() == ConversationType.GROUP
                        && !memberId.equals(senderId)
                        && !member.getUser().isBot()
                        && mentionedUserIds.contains(memberId);
                if (!member.getUser().isBot()) {
                    try {
                        messagingTemplate.convertAndSendToUser(memberId, "/queue/private", response);
                        messagingTemplate.convertAndSendToUser(memberId, "/queue/conversations", response);
                        if (sender.isBot()) {
                            messagingTemplate.convertAndSendToUser(memberId, "/queue/messages", response);
                        }
                        if (isGroupHumanMention) {
                            String mentionPreview = encrypted
                                    ? sender.getUsername() + " mentioned you"
                                    : (storedContent != null && storedContent.length() > 140
                                            ? storedContent.substring(0, 140)
                                            : (storedContent != null ? storedContent : ""));
                            messagingTemplate.convertAndSendToUser(memberId, "/queue/notifications", Map.of(
                                    "type", "MENTION",
                                    "conversationId", conversationId,
                                    "messageId", message.getId(),
                                    "senderId", senderId,
                                    "senderUsername", sender.getUsername(),
                                    "preview", mentionPreview
                            ));
                        }
                    } catch (Exception e) {
                        log.warn("Could not notify user {}: {}", memberId, e.getMessage());
                    }
                }
                boolean shouldPush = !memberId.equals(senderId)
                        && !member.getUser().isBot()
                        && msgType != MessageType.CALL
                        && msgType != MessageType.SYSTEM
                        && msgType != MessageType.LIVE_LOCATION
                        && (excludedDeviceSessionId != null || !presenceService.isOnline(memberId));
                if (shouldPush) {
                    String chatName = conversation.getType() == ConversationType.GROUP && conversation.getName() != null
                            ? conversation.getName()
                            : sender.getUsername();
                    if (isGroupHumanMention) {
                        fcmService.sendMentionToUserExcludingSession(
                                memberId,
                                conversationId,
                                message.getId(),
                                senderId,
                                sender.getUsername(),
                                chatName,
                                encrypted,
                                msgType,
                                encrypted ? null : storedContent,
                                excludedDeviceSessionId
                        );
                    } else {
                        fcmService.sendNewMessageToUserExcludingSession(
                                memberId,
                                conversationId,
                                message.getId(),
                                senderId,
                                sender.getUsername(),
                                chatName,
                                encrypted,
                                msgType,
                                encrypted ? null : storedContent,
                                excludedDeviceSessionId
                        );
                    }
                }
            }
        }
        if (conversation.getStatus() == ConversationStatus.PENDING) {
            String recipientId = members.stream()
                    .map(m -> m.getUser().getId())
                    .filter(id -> !id.equals(conversation.getRequesterId()))
                    .findFirst().orElse(null);
            if (recipientId != null) {
                messagingTemplate.convertAndSendToUser(recipientId, "/queue/notifications",
                        java.util.Map.of("type", "CHAT_REQUEST", "conversationId", conversationId));
            }
        }
        try {
            messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/typing",
                    java.util.Map.of("userId", senderId, "username", sender.getUsername(),
                            "conversationId", conversationId, "isTyping", false));
        } catch (Exception e) {
            log.warn("Could not broadcast typing stop notification: {}", e.getMessage());
        }

        // Targeted update instead of re-writing the whole conversation
        // aggregate (the collections would be re-checked on every flush).
        conversationRepository.updateLastMessageAt(conversationId, Instant.now());

        // Trigger asynchronous Bot Platform dispatch (strictly skip when sender is a bot to prevent infinite loops)
        if (!sender.isBot() && !encrypted && msgType != MessageType.CALL && msgType != MessageType.SYSTEM) {
            String callbackData = extractCallbackData(request, metadata);
            String replyToId = extractMetadataString(metadata, "replyToMessageId", null);
            Message replyToEntity = (replyToId != null)
                    ? messageRepository.findById(replyToId).orElse(null)
                    : null;
            String replyToSenderId = (replyToEntity != null && replyToEntity.getSender() != null)
                    ? replyToEntity.getSender().getId()
                    : null;
            BotIncomingMessageEvent.ReplyToMessageContext replyToContext =
                    buildBotReplyToContext(replyToEntity, conversationId);

            for (var member : members) {
                if (member.getLeftAt() == null
                        && member.getUser() != null
                        && member.getUser().isBot()
                        && !member.getUser().getId().equals(senderId)) {
                    String senderPlan = (sender.getPlanTier() == org.dr.model.enums.PlanTier.PREMIUM
                            && (sender.getPlanExpiresAt() == null || sender.getPlanExpiresAt().isAfter(Instant.now())))
                            ? org.dr.model.enums.PlanTier.PREMIUM.name()
                            : org.dr.model.enums.PlanTier.FREE.name();
                    String eventFileUrl = extractInboundFileUrl(msgType, storedContent, metadata);
                    String eventFileName = extractMetadataString(metadata, "fileName", "originalName");
                    String eventMimeType = extractMetadataString(metadata, "mimeType", "contentType");
                    Long eventFileSize = extractMetadataLong(metadata, "fileSize", "size");
                    String eventText = msgType == MessageType.TEXT
                            ? storedContent
                            : extractMetadataString(metadata, "caption", null);
                    String botUserId = member.getUser().getId();
                    boolean isBotMentioned = mentionedUserIds.contains(botUserId);
                    eventPublisher.publishEvent(BotIncomingMessageEvent.builder()
                            .messageId(message.getId())
                            .conversationId(conversationId)
                            .conversationType(conversation.getType())
                            .botUserId(botUserId)
                            .senderId(senderId)
                            .senderName(sender.getUsername())
                            .senderPlan(senderPlan)
                            .text(eventText)
                            .messageType(msgType.name())
                            .fileUrl(eventFileUrl)
                            .fileName(eventFileName)
                            .mimeType(eventMimeType)
                            .fileSize(eventFileSize)
                            .replyToMessageId(replyToId)
                            .replyToSenderId(replyToSenderId)
                            .replyToMessage(replyToContext)
                            .callbackData(callbackData)
                            .mentionedUserIds(mentionedUserIds.isEmpty() ? null : mentionedUserIds)
                            .isMentioned(isBotMentioned)
                            .sentAt(message.getCreatedAt())
                            .build());
                }
            }
        }

        return response;
    }

    @Transactional(readOnly = true)
    public MessageResponse lastMessageByConversation(String conversationId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        return messageRepository.findTopByConversationIdOrderByCreatedAtDesc(conversationId)
                .map(this::toResponse).orElse(new MessageResponse(null, conversationId, null, null, null,
                        null, false, null, null, null, null));
    }

    /**
     * The messages of a conversation.
     *
     * <p>Three flavours, all of them without the expensive COUNT query
     * ({@link Slice} instead of {@link Page}):
     * <ul>
     *   <li>{@code afterSequenceId != null} - delta sync: only the messages
     *       that are newer than the given cursor, oldest first.</li>
     *   <li>{@code before != null} - keyset pagination for "load older".</li>
     *   <li>otherwise - the newest page.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public Slice<MessageResponse> getConversationMessages(String conversationId, String userId,
            Instant before, Long afterSequenceId, Pageable pageable) {
        return getConversationMessages(conversationId, userId, before, afterSequenceId, pageable, null);
    }

    @Transactional(readOnly = true)
    public Slice<MessageResponse> getConversationMessages(String conversationId, String userId,
            Instant before, Long afterSequenceId, Pageable pageable, String viewerDeviceSessionId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(conversationId, userId)) {
            throw new UnauthorizedException("User is not a member of this conversation");
        }
        if (conversation.getStatus() == ConversationStatus.REJECTED
                || (conversation.getStatus() == ConversationStatus.PENDING
                    && !userId.equals(conversation.getRequesterId()))) {
            throw new UnauthorizedException("You cannot access this chat before accepting its request");
        }
        Slice<MessageResponse> slice;
        if (afterSequenceId != null) {
            slice = messageRepository.findByConversationIdAfterSequence(conversationId, afterSequenceId, pageable)
                    .map(this::toResponse);
        } else if (before != null) {
            slice = messageRepository.findByConversationIdBefore(conversationId, before, pageable)
                    .map(this::toResponse);
        } else {
            slice = messageRepository.findByConversationId(conversationId, pageable).map(this::toResponse);
        }
        if (viewerDeviceSessionId == null || viewerDeviceSessionId.isBlank()) {
            return slice;
        }
        List<MessageResponse> visible = slice.getContent().stream()
                .filter(m -> m.metadata() == null
                        || !viewerDeviceSessionId.equals(m.metadata().get("excludeDeviceSessionId")))
                .toList();
        return new org.springframework.data.domain.SliceImpl<>(visible, slice.getPageable(), slice.hasNext());
    }

    @Transactional
    public MessageResponse editMessage(String messageId, String userId, SendMessageRequest request) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!message.getSender().getId().equals(userId)) throw new UnauthorizedException("Only the sender can edit this message");
        if (message.getDeletedAt() != null) throw new ResourceNotFoundException("Message has been deleted");

        boolean isPrivateBotChat = message.getConversation().getType() == ConversationType.PRIVATE &&
                conversationMemberRepository.findActiveMembersWithUserOfConversation(message.getConversation().getId()).stream()
                        .anyMatch(m -> m.getLeftAt() == null && m.getUser() != null && m.getUser().isBot());
        if (isPrivateBotChat && Boolean.TRUE.equals(request.isEncrypted())) {
            throw new BotE2eeUnsupportedException("Private bot chats do not support end-to-end encryption. Send messages in plaintext.");
        }

        if (message.isEncrypted()) {
            validateEncryptedPayload(request);
        } else if (e2eeEnforce) {
            List<ConversationMember> members =
                    conversationMemberRepository.findActiveMembersWithUserOfConversation(message.getConversation().getId());
            enforceE2eeIfRequired(message.getConversation(), message.getSender(), members, message.getType(), request);
        }
        boolean keepEncrypted = message.isEncrypted() || Boolean.TRUE.equals(request.isEncrypted());
        message.setContent(keepEncrypted ? request.content() : storageUrlService.toAbsoluteUrl(request.content()));
        if (Boolean.TRUE.equals(request.isEncrypted())) {
            message.setEncrypted(true);
            if (request.encryptionAlgorithm() != null) message.setEncryptionAlgorithm(request.encryptionAlgorithm());
            if (request.senderKeyVersion() != null) message.setSenderKeyVersion(request.senderKeyVersion());
            if (request.encryptionIv() != null) message.setEncryptionIv(request.encryptionIv());
        }
        message.setEditedAt(Instant.now());
        return toResponse(messageRepository.save(message));
    }

    @Transactional
    public void deleteMessage(String messageId, String userId) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!message.getSender().getId().equals(userId)) throw new UnauthorizedException("Only the sender can delete this message");
        message.setDeletedAt(Instant.now());
        messageRepository.save(message);
    }

    @Transactional
    public void markMessageAsRead(String messageId) { messageRepository.markAsRead(messageId); }

    @Transactional
    public void markAllMessagesAsRead(String conversationId) { messageRepository.markAllAsRead(conversationId); }

    public MessageResponse toResponse(Message message) {
        List<MessageReactionResponse> reactions = null;
        if (messageReactionRepository != null) {
            reactions = messageReactionRepository.findByMessageIdWithUser(message.getId())
                    .stream()
                    .map(r -> new MessageReactionResponse(r.getEmoji(), r.getUser().getId(), r.getUser().getUsername()))
                    .toList();
            if (reactions.isEmpty()) reactions = null;
        }

        ReplyToMessageSummary replyToSummary = null;
        if (message.getMetadata() != null && message.getMetadata().get("replyToMessageId") instanceof String replyId && !replyId.isBlank()) {
            replyToSummary = messageRepository.findById(replyId.trim())
                    .map(rm -> ReplyToMessageSummary.builder()
                            .id(rm.getId())
                            .senderId(rm.getSender().getId())
                            .senderUsername(rm.getSender().getUsername())
                            .type(rm.getType())
                            .content(rm.getContent())
                            .isEncrypted(rm.isEncrypted())
                            .build())
                    .orElse(null);
        }

        return MessageResponse.builder()
                .id(message.getId())
                .conversationId(message.getConversation().getId())
                .senderId(message.getSender().getId())
                .senderUsername(message.getSender().getUsername())
                .type(message.getType())
                .content(message.getContent())
                .isRead(message.isRead())
                .createdAt(message.getCreatedAt())
                .editedAt(message.getEditedAt())
                .deletedAt(message.getDeletedAt())
                .relatedCallId(message.getRelatedCallId())
                .sequenceId(message.getSequenceId())
                .isEncrypted(message.isEncrypted())
                .encryptionAlgorithm(message.getEncryptionAlgorithm())
                .senderKeyVersion(message.getSenderKeyVersion())
                .encryptionIv(message.getEncryptionIv())
                .metadata(message.getMetadata())
                .reactions(reactions)
                .replyToMessage(replyToSummary)
                .mentionedUserIds(extractMentionedUserIds(message.getMetadata()))
                .build();
    }

    /**
     * Sends a bot message via the external Gateway API after enforcing the unsolicited message rule:
     * A bot may only message a user who has previously sent that bot a message, or a group the bot is an active member of.
     */
    @Transactional
    public MessageResponse sendBotMessageFromGateway(String botUserId,
                                                     String chatId,
                                                     String text,
                                                     List<List<InlineKeyboardButtonDto>> buttons) {
        return sendBotMessageFromGateway(botUserId, chatId, text, buttons, MessageType.TEXT, null, null, null, null);
    }

    /**
     * Sends a text, image, or file message from a bot via the external Gateway API
     * after enforcing the unsolicited message rule.
     */
    @Transactional
    public MessageResponse sendBotMessageFromGateway(String botUserId,
                                                     String chatId,
                                                     String text,
                                                     List<List<InlineKeyboardButtonDto>> buttons,
                                                     MessageType messageType,
                                                     String mediaUrl,
                                                     String fileName,
                                                     String mimeType,
                                                     Long fileSize) {
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("chatId is required");
        }
        String trimmedChatId = chatId.trim();

        if (userRepository.existsById(trimmedChatId)) {
            // Form 1: chatId is a User ID
            String targetUserId = trimmedChatId;
            if (botUserId.equals(targetUserId)) {
                throw new IllegalArgumentException("Bot cannot message itself");
            }
            String minId = botUserId.compareTo(targetUserId) < 0 ? botUserId : targetUserId;
            String maxId = botUserId.compareTo(targetUserId) < 0 ? targetUserId : botUserId;
            String privateKey = minId + "_" + maxId;

            java.util.Optional<Conversation> convOpt = conversationRepository.findByPrivateKey(privateKey);
            if (convOpt.isEmpty() || !messageRepository.existsByConversationIdAndSenderId(convOpt.get().getId(), targetUserId)) {
                throw new UnauthorizedException("Bots cannot send unsolicited messages. The user must message the bot first.");
            }
        } else if (conversationRepository.existsById(trimmedChatId)) {
            // Form 2: chatId is a Conversation ID
            Conversation conversation = conversationRepository.findById(trimmedChatId)
                    .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
            boolean isMember = conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(trimmedChatId, botUserId);
            if (!isMember) {
                throw new UnauthorizedException("Bot is not an active member of this conversation");
            }

            if (conversation.getType() == ConversationType.PRIVATE) {
                List<ConversationMember> activeMembers = conversationMemberRepository.findActiveMembersWithUserOfConversation(trimmedChatId);
                String otherUserId = activeMembers.stream()
                        .map(m -> m.getUser().getId())
                        .filter(id -> !id.equals(botUserId))
                        .findFirst()
                        .orElse(null);

                if (otherUserId == null || !messageRepository.existsByConversationIdAndSenderId(trimmedChatId, otherUserId)) {
                    throw new UnauthorizedException("Bots cannot send unsolicited messages. The user must message the bot first.");
                }
            }
        } else {
            throw new ResourceNotFoundException("Target chat or user not found: " + trimmedChatId);
        }

        String targetConversationId = resolveBotTargetConversationId(botUserId, trimmedChatId);
        markBotConversationReadInternal(botUserId, targetConversationId);

        return sendBotMediaOrTextExcludingDevice(
                botUserId, trimmedChatId, text, buttons, messageType, mediaUrl, fileName, mimeType, fileSize, null);
    }

    /**
     * Executes a trusted handoff from one official app bot to another official app bot
     * (e.g. In Love Assistance -> Resume Builder), initiating a warm direct greeting in the
     * target user's private chat with the target bot.
     */
    @Transactional
    public MessageResponse sendOfficialBotHandoff(Bot sourceBot,
                                                  Bot targetBot,
                                                  String targetUserId,
                                                  String sourceConversationId,
                                                  String userMessage,
                                                  String greetingText) {
        if (sourceBot == null || (!sourceBot.isOfficial() && !sourceBot.isSystem())) {
            throw new UnauthorizedException("Only official app bots can initiate bot-to-bot handoffs");
        }
        if (targetBot == null || !targetBot.isActive() || (!targetBot.isOfficial() && !targetBot.isSystem())) {
            throw new UnauthorizedException("Target bot must be an active official app bot");
        }
        if (sourceBot.getId().equals(targetBot.getId())) {
            throw new IllegalArgumentException("Source and target bots must be different");
        }
        User targetUser = userRepository.findById(targetUserId.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Target user not found"));
        if (targetUser.isBot()) {
            throw new IllegalArgumentException("Cannot hand off to a bot user");
        }

        String sourceBotUserId = sourceBot.getBotUser().getId();
        boolean sharesContext = (sourceConversationId != null && !sourceConversationId.isBlank()
                && conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(
                        sourceConversationId.trim(), sourceBotUserId)
                && conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(
                        sourceConversationId.trim(), targetUser.getId()))
                || conversationMemberRepository.existsSharedActiveConversation(sourceBotUserId, targetUser.getId());
        if (!sharesContext) {
            throw new UnauthorizedException("Target user has no active conversation with the source official bot");
        }

        ConversationResponse privateConv = conversationService.getOrCreatePrivateConversation(
                targetUser.getId(),
                new CreatePrivateConversationRequest(targetBot.getBotUser().getId())
        );

        String targetBotUserId = targetBot.getBotUser().getId();
        boolean botAlreadyMessaged = messageRepository.existsByConversationIdAndSenderId(
                privateConv.id(), targetBotUserId);
        if (botAlreadyMessaged) {
            boolean userReplied = messageRepository.existsByConversationIdAndSenderId(
                    privateConv.id(), targetUser.getId());
            java.util.Optional<Message> latestOpt =
                    messageRepository.findTopByConversationIdOrderByCreatedAtDesc(privateConv.id());
            boolean recentBotHandoff = latestOpt
                    .filter(m -> m.getSender() != null && targetBotUserId.equals(m.getSender().getId()))
                    .filter(m -> m.getCreatedAt() != null
                            && m.getCreatedAt().isAfter(Instant.now().minus(java.time.Duration.ofHours(12))))
                    .isPresent();
            if (!userReplied || recentBotHandoff) {
                log.info("[BotHandoff] Skipping duplicate DM from @{} to user {} (userReplied={}, recentBotHandoff={})",
                        targetBot.getBotUser().getUsername(), targetUser.getId(), userReplied, recentBotHandoff);
                return latestOpt.map(this::toResponse).orElse(null);
            }
        }

        String trimmedGreeting = (greetingText != null && !greetingText.isBlank())
                ? greetingText.trim()
                : String.format(
                        "សួស្តី %s! %s បានប្រាប់ខ្ញុំថាអ្នកកំពុងត្រូវការជំនួយផ្នែកនេះ — តើអ្នកចង់ចាប់ផ្តើមពីចំណុចណាដែរ?",
                        targetUser.getUsername(),
                        sourceBot.getName()
                );

        MessageResponse sent = sendBotMediaOrTextExcludingDevice(
                targetBot.getBotUser().getId(),
                privateConv.id(),
                trimmedGreeting,
                null,
                MessageType.TEXT,
                null,
                null,
                null,
                null,
                null
        );

        if (targetBot.getWebhookUrl() != null && !targetBot.getWebhookUrl().isBlank()
                && userMessage != null && !userMessage.isBlank()) {
            eventPublisher.publishEvent(BotIncomingMessageEvent.builder()
                    .messageId(sent.id())
                    .conversationId(privateConv.id())
                    .conversationType(ConversationType.PRIVATE)
                    .botUserId(targetBot.getBotUser().getId())
                    .senderId(targetUser.getId())
                    .senderName(targetUser.getUsername())
                    .text(userMessage.trim())
                    .messageType(MessageType.TEXT.name())
                    .sentAt(Instant.now())
                    .build());
        }
        return sent;
    }

    /**
     * Broadcasts a typing/recording indicator from a bot to the target conversation's
     * STOMP typing topic ({@code /topic/conversations/{conversationId}/typing}),
     * and marks prior messages as read when the bot begins typing.
     */
    @Transactional
    public String sendBotChatAction(String botUserId, String chatId, boolean isTyping) {
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("chatId is required");
        }
        String targetConversationId = resolveBotTargetConversationId(botUserId, chatId.trim());
        User botUser = userRepository.findById(botUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot user not found"));

        if (isTyping) {
            markBotConversationReadInternal(botUserId, targetConversationId, botUser.getUsername());
        }

        messagingTemplate.convertAndSend(
                "/topic/conversations/" + targetConversationId + "/typing",
                java.util.Map.of(
                        "userId", botUserId,
                        "username", botUser.getUsername(),
                        "conversationId", targetConversationId,
                        "isTyping", isTyping
                )
        );
        return targetConversationId;
    }

    /**
     * Explicitly marks all prior messages in a conversation as read by the bot.
     */
    @Transactional
    public String markBotConversationAsRead(String botUserId, String chatId) {
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("chatId is required");
        }
        String targetConversationId = resolveBotTargetConversationId(botUserId, chatId.trim());
        User botUser = userRepository.findById(botUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot user not found"));
        markBotConversationReadInternal(botUserId, targetConversationId, botUser.getUsername());
        return targetConversationId;
    }

    private void markBotConversationReadInternal(String botUserId, String conversationId) {
        String username = userRepository.findById(botUserId).map(User::getUsername).orElse("bot");
        markBotConversationReadInternal(botUserId, conversationId, username);
    }

    private void markBotConversationReadInternal(String botUserId, String conversationId, String botUsername) {
        messageRepository.markAllAsRead(conversationId);
        try {
            messagingTemplate.convertAndSend(
                    "/topic/conversations/" + conversationId + "/read",
                    java.util.Map.of(
                            "conversationId", conversationId,
                            "userId", botUserId,
                            "username", botUsername,
                            "isRead", true
                    )
            );
        } catch (Exception e) {
            log.debug("Could not broadcast bot read receipt for {}: {}", conversationId, e.getMessage());
        }
    }

    private String resolveBotTargetConversationId(String botUserId, String trimmedChatId) {
        if (userRepository.existsById(trimmedChatId)) {
            if (botUserId.equals(trimmedChatId)) {
                throw new IllegalArgumentException("Bot cannot message itself");
            }
            String minId = botUserId.compareTo(trimmedChatId) < 0 ? botUserId : trimmedChatId;
            String maxId = botUserId.compareTo(trimmedChatId) < 0 ? trimmedChatId : botUserId;
            Conversation conv = conversationRepository.findByPrivateKey(minId + "_" + maxId)
                    .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
            return conv.getId();
        }
        if (conversationRepository.existsById(trimmedChatId)) {
            boolean isMember = conversationMemberRepository.existsByConversationIdAndUserIdAndLeftAtIsNull(
                    trimmedChatId, botUserId);
            if (!isMember) {
                throw new UnauthorizedException("Bot is not an active member of this conversation");
            }
            return trimmedChatId;
        }
        throw new ResourceNotFoundException("Target chat or user not found: " + trimmedChatId);
    }

    /**
     * Sends a message from a Bot user to either a target user ID (creating/reusing an
     * auto-accepted private conversation) or an existing conversation ID that the bot belongs to.
     */
    @Transactional
    public MessageResponse sendBotMessage(String botUserId,
                                          String chatId,
                                          String text,
                                          List<List<InlineKeyboardButtonDto>> buttons) {
        return sendBotMessageExcludingDevice(botUserId, chatId, text, buttons, null);
    }

    /**
     * Sends a message from a Bot / Official System account while excluding a specific
     * {@code DeviceSession} from receiving the FCM push notification (e.g., login alerts).
     */
    @Transactional
    public MessageResponse sendBotMessageExcludingDevice(String botUserId,
                                                         String chatId,
                                                         String text,
                                                         List<List<InlineKeyboardButtonDto>> buttons,
                                                         String excludedDeviceSessionId) {
        return sendBotMediaOrTextExcludingDevice(
                botUserId, chatId, text, buttons, MessageType.TEXT, null, null, null, null, excludedDeviceSessionId);
    }

    private MessageResponse sendBotMediaOrTextExcludingDevice(String botUserId,
                                                              String chatId,
                                                              String text,
                                                              List<List<InlineKeyboardButtonDto>> buttons,
                                                              MessageType messageType,
                                                              String mediaUrl,
                                                              String fileName,
                                                              String mimeType,
                                                              Long fileSize,
                                                              String excludedDeviceSessionId) {
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("chatId is required");
        }
        boolean hasMedia = mediaUrl != null && !mediaUrl.isBlank();
        if (!hasMedia && (text == null || text.isBlank())) {
            throw new IllegalArgumentException("text or mediaUrl is required");
        }
        User botUser = userRepository.findById(botUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Bot user not found"));
        if (!botUser.isBot()) {
            throw new UnauthorizedException("Sender is not a bot account");
        }

        String trimmedChatId = chatId.trim();
        String targetConversationId;
        if (userRepository.existsById(trimmedChatId)) {
            if (botUserId.equals(trimmedChatId)) {
                throw new IllegalArgumentException("Bot cannot message itself");
            }
            ConversationResponse conv = conversationService.getOrCreatePrivateConversation(
                    botUserId, new CreatePrivateConversationRequest(trimmedChatId));
            targetConversationId = conv.id();
        } else if (conversationRepository.existsById(trimmedChatId)) {
            targetConversationId = trimmedChatId;
        } else {
            throw new ResourceNotFoundException("Target chat or user not found: " + trimmedChatId);
        }

        MessageType resolvedType = hasMedia
                ? (messageType != null && messageType != MessageType.TEXT ? messageType : MessageType.FILE)
                : MessageType.TEXT;
        String storedContent = hasMedia ? mediaUrl.trim() : text;

        Map<String, Object> metadata = null;
        if (buttons != null && !buttons.isEmpty()) {
            metadata = new LinkedHashMap<>();
            metadata.put("buttons", buttons);
        }
        if (hasMedia) {
            if (metadata == null) metadata = new LinkedHashMap<>();
            metadata.put("fileUrl", mediaUrl.trim());
            if (text != null && !text.isBlank()) metadata.put("caption", text);
            if (fileName != null && !fileName.isBlank()) metadata.put("fileName", fileName.trim());
            if (mimeType != null && !mimeType.isBlank()) metadata.put("mimeType", mimeType.trim());
            if (fileSize != null && fileSize >= 0) metadata.put("fileSize", fileSize);
        }
        if (excludedDeviceSessionId != null && !excludedDeviceSessionId.isBlank()) {
            if (metadata == null) {
                metadata = new LinkedHashMap<>();
            }
            metadata.put("excludeDeviceSessionId", excludedDeviceSessionId);
        }

        SendMessageRequest req = new SendMessageRequest(
                storedContent,
                resolvedType,
                false,
                null,
                null,
                null,
                metadata,
                null
        );
        return sendMessageInternal(targetConversationId, botUserId, req, excludedDeviceSessionId);
    }

    private static BotIncomingMessageEvent.ReplyToMessageContext buildBotReplyToContext(
            Message replyMsg, String expectedConversationId) {
        if (replyMsg == null
                || replyMsg.getDeletedAt() != null
                || replyMsg.isEncrypted()
                || replyMsg.getConversation() == null
                || !expectedConversationId.equals(replyMsg.getConversation().getId())) {
            return null;
        }
        MessageType replyType = replyMsg.getType();
        Map<String, Object> replyMeta = replyMsg.getMetadata();
        String replyText = (replyType == null || replyType == MessageType.TEXT)
                ? replyMsg.getContent()
                : extractMetadataString(replyMeta, "caption", null);
        return BotIncomingMessageEvent.ReplyToMessageContext.builder()
                .messageId(replyMsg.getId())
                .senderId(replyMsg.getSender() != null ? replyMsg.getSender().getId() : null)
                .senderName(replyMsg.getSender() != null ? replyMsg.getSender().getUsername() : null)
                .text(replyText)
                .messageType(replyType != null ? replyType.name() : null)
                .fileUrl(extractInboundFileUrl(replyType, replyMsg.getContent(), replyMeta))
                .fileName(extractMetadataString(replyMeta, "fileName", "originalName"))
                .mimeType(extractMetadataString(replyMeta, "mimeType", "contentType"))
                .fileSize(extractMetadataLong(replyMeta, "fileSize", "size"))
                .build();
    }

    private static String extractInboundFileUrl(MessageType msgType, String storedContent, Map<String, Object> metadata) {
        if (msgType == null || msgType == MessageType.TEXT) {
            return null;
        }
        String fromMeta = extractMetadataString(metadata, "fileUrl", "url");
        if (fromMeta != null) {
            return fromMeta;
        }
        return (storedContent != null && !storedContent.isBlank()) ? storedContent.trim() : null;
    }

    private static String extractMetadataString(Map<String, Object> metadata, String primaryKey, String fallbackKey) {
        if (metadata == null) return null;
        Object v = metadata.get(primaryKey);
        if (v instanceof String s && !s.isBlank()) return s.trim();
        if (fallbackKey != null) {
            Object fb = metadata.get(fallbackKey);
            if (fb instanceof String s2 && !s2.isBlank()) return s2.trim();
        }
        return null;
    }

    private static Long extractMetadataLong(Map<String, Object> metadata, String primaryKey, String fallbackKey) {
        if (metadata == null) return null;
        Object v = metadata.get(primaryKey);
        if (v instanceof Number n) return n.longValue();
        if (fallbackKey != null) {
            Object fb = metadata.get(fallbackKey);
            if (fb instanceof Number n2) return n2.longValue();
        }
        return null;
    }

    private List<String> resolveMentionedUserIds(SendMessageRequest request,
                                                 boolean encrypted,
                                                 List<ConversationMember> activeMembers) {
        if (activeMembers == null || activeMembers.isEmpty()) {
            return List.of();
        }
        Set<String> activeMemberIds = new LinkedHashSet<>();
        Map<String, String> memberIdByLowerUsername = new LinkedHashMap<>();
        for (ConversationMember member : activeMembers) {
            if (member.getLeftAt() == null && member.getUser() != null) {
                String uid = member.getUser().getId();
                activeMemberIds.add(uid);
                if (member.getUser().getUsername() != null && !member.getUser().getUsername().isBlank()) {
                    memberIdByLowerUsername.putIfAbsent(
                            member.getUser().getUsername().trim().toLowerCase(Locale.ROOT),
                            uid);
                }
            }
        }

        Set<String> resolved = new LinkedHashSet<>();
        if (request.mentionedUserIds() != null) {
            for (String rawId : request.mentionedUserIds()) {
                if (rawId != null && !rawId.isBlank()) {
                    String trimmed = rawId.trim();
                    if (activeMemberIds.contains(trimmed)) {
                        resolved.add(trimmed);
                    }
                }
            }
        }

        if (!encrypted) {
            collectMentionsFromText(request.content(), memberIdByLowerUsername, resolved);
            if (request.metadata() != null && request.metadata().get("caption") instanceof String caption) {
                collectMentionsFromText(caption, memberIdByLowerUsername, resolved);
            }
        }
        return resolved.isEmpty() ? List.of() : List.copyOf(resolved);
    }

    private static void collectMentionsFromText(String text,
                                                Map<String, String> memberIdByLowerUsername,
                                                Set<String> resolved) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher matcher = MENTION_TOKEN_PATTERN.matcher(text);
        while (matcher.find()) {
            String usernameKey = matcher.group(1).toLowerCase(Locale.ROOT);
            String userId = memberIdByLowerUsername.get(usernameKey);
            if (userId != null) {
                resolved.add(userId);
            }
        }
    }

    private static List<String> extractMentionedUserIds(Map<String, Object> metadata) {
        if (metadata == null) {
            return List.of();
        }
        Object raw = metadata.get("mentionedUserIds");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                ids.add(s.trim());
            }
        }
        return ids.isEmpty() ? List.of() : List.copyOf(ids);
    }

    private Map<String, Object> buildMessageMetadata(SendMessageRequest request) {
        Map<String, Object> metadata = null;
        if (request.metadata() != null && !request.metadata().isEmpty()) {
            metadata = new LinkedHashMap<>(request.metadata());
        }
        if (request.callbackData() != null && !request.callbackData().isBlank()) {
            if (metadata == null) {
                metadata = new LinkedHashMap<>();
            }
            metadata.putIfAbsent("callbackData", request.callbackData().trim());
        }
        if (request.replyToMessageId() != null && !request.replyToMessageId().isBlank()) {
            if (metadata == null) {
                metadata = new LinkedHashMap<>();
            }
            metadata.putIfAbsent("replyToMessageId", request.replyToMessageId().trim());
        }
        return metadata;
    }

    private String extractCallbackData(SendMessageRequest request, Map<String, Object> metadata) {
        if (request.callbackData() != null && !request.callbackData().isBlank()) {
            return request.callbackData().trim();
        }
        if (metadata != null && metadata.get("callbackData") instanceof String cb && !cb.isBlank()) {
            return cb.trim();
        }
        return null;
    }

    @Transactional
    public MessageResponse sendPrivateMessage(String senderId, CreatePrivateConversationRequest recipient,
            SendMessageRequest request) {
        if (senderId.equals(recipient.recipientId())) throw new IllegalArgumentException("Cannot message yourself");
        ConversationResponse conversation = conversationService.getOrCreatePrivateConversation(senderId, recipient);
        return sendMessage(conversation.id(), senderId, request);
    }

    private void bindReferencedMediaObjectConversation(String content,
                                                       Map<String, Object> metadata,
                                                       String senderId,
                                                       String conversationId) {
        if (mediaObjectRepository == null) {
            return;
        }
        if (metadata != null && metadata.get("mediaObjectId") instanceof String mediaId
                && MediaAccessService.isValidOpaqueId(mediaId)) {
            attachConversationIfUnboundOwner(mediaId, senderId, conversationId);
        }
        if (content != null && content.contains(MediaAccessService.MEDIA_FILES_PATH_PREFIX)) {
            Matcher matcher = PROTECTED_MEDIA_PATH_PATTERN.matcher(content);
            while (matcher.find()) {
                attachConversationIfUnboundOwner(matcher.group(1), senderId, conversationId);
            }
        }
        if (metadata != null) {
            for (String key : List.of("fileUrl", "url")) {
                if (metadata.get(key) instanceof String metaUrl
                        && metaUrl.contains(MediaAccessService.MEDIA_FILES_PATH_PREFIX)) {
                    Matcher matcher = PROTECTED_MEDIA_PATH_PATTERN.matcher(metaUrl);
                    while (matcher.find()) {
                        attachConversationIfUnboundOwner(matcher.group(1), senderId, conversationId);
                    }
                }
            }
        }
    }

    /**
     * Enforces server-side E2EE policy when {@code app.e2ee.enforce=true}.
     * Exempt types: CALL, GROUP_CALL_INVITE, SYSTEM, LIVE_LOCATION, FILE, and VOICE (audio notes are
     * not E2EE yet). Bot exemption applies ONLY to PRIVATE conversations with a bot.
     */
    private void enforceE2eeIfRequired(Conversation conversation,
                                       User sender,
                                       List<ConversationMember> activeMembers,
                                       MessageType msgType,
                                       SendMessageRequest request) {
        if (!e2eeEnforce) {
            return;
        }
        if (sender != null && sender.isBot()) {
            return;
        }
        if (conversation != null && conversation.getType() == ConversationType.PRIVATE) {
            boolean hasBotMember = activeMembers != null && activeMembers.stream()
                    .anyMatch(m -> m.getLeftAt() == null && m.getUser() != null && m.getUser().isBot());
            if (hasBotMember) {
                return;
            }
        }
        // Only TEXT, IMAGE, and VIDEO are E2EE-enforced; CALL, GROUP_CALL_INVITE, SYSTEM,
        // LIVE_LOCATION, FILE, and VOICE (audio) remain exempt for now.
        if (msgType != MessageType.TEXT && msgType != MessageType.IMAGE && msgType != MessageType.VIDEO) {
            return;
        }
        validateEncryptedPayload(request);
    }

    private void validateEncryptedPayload(SendMessageRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.isEncrypted())) {
            throw new E2eeRequiredException("End-to-end encryption (isEncrypted=true) is required for this message");
        }
        String alg = request.encryptionAlgorithm() != null ? request.encryptionAlgorithm().trim() : "";
        Set<String> allowed = parseAllowedAlgorithms();
        if (alg.isEmpty() || !allowed.contains(alg)) {
            throw new E2eeRequiredException("Unsupported or missing encryptionAlgorithm");
        }
    }

    private Set<String> parseAllowedAlgorithms() {
        if (allowedAlgorithmsRaw == null || allowedAlgorithmsRaw.isBlank()) {
            return Set.of("X25519-AES-GCM");
        }
        return Arrays.stream(allowedAlgorithmsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    void setE2eeEnforce(boolean e2eeEnforce) {
        this.e2eeEnforce = e2eeEnforce;
    }

    void setAllowedAlgorithmsRaw(String allowedAlgorithmsRaw) {
        this.allowedAlgorithmsRaw = allowedAlgorithmsRaw;
    }

    private void attachConversationIfUnboundOwner(String mediaObjectId, String senderId, String conversationId) {
        mediaObjectRepository.findById(mediaObjectId).ifPresent(obj -> {
            if (senderId.equals(obj.getUploaderId())
                    && (obj.getConversationId() == null || obj.getConversationId().isBlank())) {
                obj.setConversationId(conversationId);
                mediaObjectRepository.save(obj);
            }
        });
    }
}
