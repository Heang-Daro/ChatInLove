package org.dr.service.policy;

import lombok.RequiredArgsConstructor;
import org.dr.dto.response.ConversationPermissionsResponse;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.MessageType;
import org.dr.repository.BotRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.UserRepository;
import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Default Strategy-based implementation of {@link ConversationPermissionPolicy}.
 * <p>
 * Centralizes all member, bot-capability, and chat-request status rules so controllers
 * and domain services stay decoupled and open to extension via {@link MessageCapabilityRule}.
 */
@Service
@RequiredArgsConstructor
public class DefaultConversationPermissionPolicy implements ConversationPermissionPolicy {

    /**
     * Strategy interface for checking message-type-specific member and bot capabilities (OCP).
     */
    @FunctionalInterface
    private interface MessageCapabilityRule {
        void validate(ConversationMember senderMember, List<Bot> activeBots);
    }

    private static final Map<MessageType, MessageCapabilityRule> MESSAGE_CAPABILITY_RULES = buildCapabilityRules();

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository conversationMemberRepository;

    private static Map<MessageType, MessageCapabilityRule> buildCapabilityRules() {
        MessageCapabilityRule fileOrMediaRule = (senderMember, activeBots) -> {
            if (!senderMember.isCanSendMedia()) {
                throw new UnauthorizedException("You do not have permission to send files or media in this conversation");
            }
            for (Bot bot : activeBots) {
                if (!bot.isAllowFiles()) {
                    throw new UnauthorizedException("This bot does not accept file or media attachments");
                }
            }
        };

        MessageCapabilityRule voiceRule = (senderMember, activeBots) -> {
            if (!senderMember.isCanSendVoice()) {
                throw new UnauthorizedException("You do not have permission to send voice messages in this conversation");
            }
            for (Bot bot : activeBots) {
                if (!bot.isAllowVoice()) {
                    throw new UnauthorizedException("This bot does not accept voice messages");
                }
            }
        };

        EnumMap<MessageType, MessageCapabilityRule> rules = new EnumMap<>(MessageType.class);
        rules.put(MessageType.IMAGE, fileOrMediaRule);
        rules.put(MessageType.VIDEO, fileOrMediaRule);
        rules.put(MessageType.FILE, fileOrMediaRule);
        rules.put(MessageType.VOICE, voiceRule);
        return Map.copyOf(rules);
    }

    @Override
    public ConversationPermissionsResponse evaluatePermissions(
            Conversation conversation,
            List<ConversationMember> members,
            Map<String, Bot> botsByBotUserId,
            String viewerUserId) {

        boolean canSendMessages = true;
        boolean canSendFiles = true;
        boolean canSendVoice = true;
        boolean canStartCalls = true;
        boolean isBotConversation = false;
        boolean isOfficial = false;
        boolean isVerified = false;

        ConversationStatus status = conversation != null ? conversation.getStatus() : null;
        if (status == ConversationStatus.REJECTED) {
            canSendMessages = false;
            canSendFiles = false;
            canSendVoice = false;
            canStartCalls = false;
        } else if (status == ConversationStatus.PENDING) {
            canStartCalls = false;
            if (viewerUserId != null && !viewerUserId.equals(conversation.getRequesterId())) {
                canSendMessages = false;
                canSendFiles = false;
                canSendVoice = false;
            }
        }

        if (members != null) {
            for (ConversationMember m : members) {
                if (viewerUserId != null && m.getUser() != null && viewerUserId.equals(m.getUser().getId())) {
                    canSendMessages &= m.isCanSendMessages();
                    canSendFiles &= m.isCanSendMedia();
                    canSendVoice &= m.isCanSendVoice();
                    canStartCalls &= m.isCanStartCalls();
                }
                if (m.getUser() != null && m.getUser().isBot()) {
                    isBotConversation = true;
                    Bot bot = botsByBotUserId != null ? botsByBotUserId.get(m.getUser().getId()) : null;
                    if (bot != null) {
                        isOfficial |= bot.isOfficial();
                        isVerified |= bot.isVerified() || bot.isOfficial() || m.getUser().isVerified();
                        canSendMessages &= bot.isAllowUserMessages();
                        canStartCalls &= bot.isAllowCalls();
                        canSendVoice &= bot.isAllowVoice();
                        canSendFiles &= bot.isAllowFiles();
                    } else {
                        canStartCalls = false;
                        canSendVoice = false;
                    }
                }
            }
        }

        return ConversationPermissionsResponse.builder()
                .canSendMessages(canSendMessages)
                .canSendFiles(canSendFiles)
                .canSendVoice(canSendVoice)
                .canStartCalls(canStartCalls)
                .isBotConversation(isBotConversation)
                .isOfficial(isOfficial)
                .isVerified(isVerified)
                .build();
    }

    @Override
    public void assertCanSendMessage(
            Conversation conversation,
            ConversationMember senderMember,
            MessageType messageType,
            List<ConversationMember> members) {
        if (!senderMember.isCanSendMessages()) {
            throw new UnauthorizedException("You do not have permission to send messages in this conversation");
        }

        List<String> botUserIds = members.stream()
                .filter(m -> m.getLeftAt() == null && m.getUser() != null && m.getUser().isBot())
                .map(m -> m.getUser().getId())
                .toList();

        List<Bot> activeBots = botUserIds.isEmpty()
                ? List.of()
                : botRepository.findByBotUserIdInWithUser(botUserIds);

        if (!senderMember.getUser().isBot()) {
            for (Bot bot : activeBots) {
                if (!bot.isAllowUserMessages()) {
                    throw new UnauthorizedException("You cannot reply to official system notifications");
                }
            }
        }

        MessageCapabilityRule rule = MESSAGE_CAPABILITY_RULES.get(messageType);
        if (rule == null) {
            return;
        }

        rule.validate(senderMember, activeBots);
    }

    @Override
    public Optional<CallPermissionDenial> checkPrivateCallAllowed(
            String callerId,
            String receiverId,
            String conversationId) {

        Optional<User> targetUserOpt = userRepository.findById(receiverId);
        if (targetUserOpt.isPresent() && targetUserOpt.get().isBot()) {
            boolean allowed = botRepository.findByBotUserIdWithUser(receiverId)
                    .map(Bot::isAllowCalls)
                    .orElse(false);
            if (!allowed) {
                return Optional.of(new CallPermissionDenial("BOT_CALLS_NOT_ALLOWED", conversationId != null ? conversationId : ""));
            }
        }

        if (conversationId != null && !conversationId.isBlank()) {
            boolean memberCanCall = conversationMemberRepository.findByConversationIdAndUserId(conversationId, callerId)
                    .map(ConversationMember::isCanStartCalls)
                    .orElse(true);
            if (!memberCanCall) {
                return Optional.of(new CallPermissionDenial("CALL_PERMISSION_DENIED", conversationId));
            }
        }

        Optional<Conversation> convOpt = resolvePrivateConversation(callerId, receiverId, conversationId);
        if (convOpt.isPresent()) {
            ConversationStatus status = convOpt.get().getStatus();
            if (status == ConversationStatus.PENDING || status == ConversationStatus.REJECTED) {
                String resolvedConvId = (conversationId != null && !conversationId.isBlank())
                        ? conversationId
                        : convOpt.get().getId();
                return Optional.of(new CallPermissionDenial("CHAT_REQUEST_NOT_ACCEPTED", resolvedConvId));
            }
        }

        return Optional.empty();
    }

    @Override
    public Optional<CallPermissionDenial> checkGroupCallAllowed(String callerId, String conversationId) {
        boolean memberCanCall = conversationMemberRepository.findByConversationIdAndUserId(conversationId, callerId)
                .map(ConversationMember::isCanStartCalls)
                .orElse(true);
        if (!memberCanCall) {
            return Optional.of(new CallPermissionDenial("CALL_PERMISSION_DENIED", conversationId));
        }
        return Optional.empty();
    }

    @Override
    public void assertBotCanJoinGroup(Bot bot) {
        if (bot != null && (bot.isSystem() || !bot.isAllowGroupInvite())) {
            throw new IllegalArgumentException("This bot cannot be added to group conversations");
        }
    }

    private Optional<Conversation> resolvePrivateConversation(String callerId, String receiverId, String conversationId) {
        if (conversationId != null && !conversationId.isBlank()) {
            return conversationRepository.findById(conversationId);
        }
        String minId = callerId.compareTo(receiverId) < 0 ? callerId : receiverId;
        String maxId = callerId.compareTo(receiverId) < 0 ? receiverId : callerId;
        return conversationRepository.findByPrivateKey(minId + "_" + maxId);
    }
}
