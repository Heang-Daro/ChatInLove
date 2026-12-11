package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.dto.response.MessageReactionResponse;
import org.dr.exception.ResourceNotFoundException;
import org.dr.exception.UnauthorizedException;
import org.dr.model.ConversationMember;
import org.dr.model.Message;
import org.dr.model.MessageReaction;
import org.dr.model.User;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.MessageReactionRepository;
import org.dr.repository.MessageRepository;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class MessageReactionService {

    private final MessageReactionRepository messageReactionRepository;
    private final MessageRepository messageRepository;
    private final ConversationMemberRepository conversationMemberRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Transactional
    public List<MessageReactionResponse> toggleReaction(User user, String messageId, String rawEmoji) {
        if (user == null) {
            throw new UnauthorizedException("Authentication required");
        }
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("Message ID is required");
        }
        if (rawEmoji == null || rawEmoji.isBlank()) {
            throw new IllegalArgumentException("Emoji is required");
        }

        String emoji = rawEmoji.trim();
        Message message = messageRepository.findById(messageId.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Message not found: " + messageId));

        String conversationId = message.getConversation().getId();
        Optional<ConversationMember> memberOpt = conversationMemberRepository.findByConversationIdAndUserId(conversationId, user.getId());
        if (memberOpt.isEmpty() || memberOpt.get().getLeftAt() != null) {
            throw new UnauthorizedException("User is not an active member of this conversation");
        }

        Optional<MessageReaction> existingOpt = messageReactionRepository.findByMessageIdAndUserId(message.getId(), user.getId());
        if (existingOpt.isPresent()) {
            MessageReaction existing = existingOpt.get();
            if (existing.getEmoji().equals(emoji)) {
                // Same emoji -> remove reaction (toggle off)
                messageReactionRepository.delete(existing);
                log.info("[Reaction] User {} removed reaction {} on msg {}", user.getId(), emoji, message.getId());
            } else {
                // Different emoji -> update reaction
                existing.setEmoji(emoji);
                messageReactionRepository.save(existing);
                log.info("[Reaction] User {} changed reaction to {} on msg {}", user.getId(), emoji, message.getId());
            }
        } else {
            // New reaction
            MessageReaction reaction = MessageReaction.builder()
                    .message(message)
                    .user(user)
                    .emoji(emoji)
                    .createdAt(Instant.now())
                    .build();
            messageReactionRepository.save(reaction);
            log.info("[Reaction] User {} added reaction {} on msg {}", user.getId(), emoji, message.getId());
        }

        List<MessageReactionResponse> updatedReactions = getMessageReactions(message.getId());

        // Broadcast reaction update event via WebSocket STOMP
        Map<String, Object> event = Map.of(
                "type", "MESSAGE_REACTION",
                "conversationId", conversationId,
                "messageId", message.getId(),
                "reactions", updatedReactions
        );
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, event);

        return updatedReactions;
    }

    @Transactional(readOnly = true)
    public List<MessageReactionResponse> getMessageReactions(String messageId) {
        return messageReactionRepository.findByMessageIdWithUser(messageId)
                .stream()
                .map(r -> new MessageReactionResponse(r.getEmoji(), r.getUser().getId(), r.getUser().getUsername()))
                .toList();
    }
}
