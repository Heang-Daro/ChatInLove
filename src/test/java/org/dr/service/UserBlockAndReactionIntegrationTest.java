package org.dr.service;

import org.dr.dto.request.CreatePrivateConversationRequest;
import org.dr.dto.request.SendMessageRequest;
import org.dr.dto.response.ConversationResponse;
import org.dr.dto.response.MessageReactionResponse;
import org.dr.dto.response.MessageResponse;
import org.dr.dto.response.UserBlockResponse;
import org.dr.exception.UnauthorizedException;
import org.dr.model.User;
import org.dr.model.enums.MessageType;
import org.dr.model.enums.UserRole;
import org.dr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import(ConversationService.class)
class UserBlockAndReactionIntegrationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private MessageReactionRepository messageReactionRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private ConversationMemberRepository conversationMemberRepository;
    @Autowired private ConversationService conversationService;
    @Autowired private TestEntityManager entityManager;

    private UserBlockService userBlockService;
    private MessageReactionService reactionService;
    private MessageService messageService;

    private User alice;
    private User bob;

    @BeforeEach
    void setUp() {
        RecordingMessagingTemplate messagingTemplate = new RecordingMessagingTemplate();

        userBlockService = new UserBlockService(userBlockRepository, userRepository);
        reactionService = new MessageReactionService(
                messageReactionRepository, messageRepository, conversationMemberRepository, messagingTemplate);

        messageService = new MessageService(
                messageRepository,
                conversationRepository,
                conversationService,
                conversationMemberRepository,
                userRepository,
                messagingTemplate,
                new StorageUrlService(),
                new PresenceService(messagingTemplate),
                new FcmService(),
                event -> {},
                null
        );
        org.springframework.test.util.ReflectionTestUtils.setField(messageService, "userBlockService", userBlockService);
        org.springframework.test.util.ReflectionTestUtils.setField(messageService, "messageReactionRepository", messageReactionRepository);

        alice = entityManager.persist(User.builder()
                .username("alice_sync")
                .email("alice_sync@test.com")
                .passwordHash("hash")
                .role(UserRole.USER)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        bob = entityManager.persist(User.builder()
                .username("bob_sync")
                .email("bob_sync@test.com")
                .passwordHash("hash")
                .role(UserRole.USER)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        entityManager.flush();
    }

    @Test
    @DisplayName("User blocking prevents private chat messages between blocked users")
    void blockingEnforcesMessageRestrictions() {
        // 1. Block bob
        UserBlockResponse blockRes = userBlockService.blockUser(alice, bob.getId());
        assertThat(blockRes.userId()).isEqualTo(bob.getId());
        assertThat(userBlockService.isBlocked(alice.getId(), bob.getId())).isTrue();

        // 2. Alice attempts to send private message to Bob -> UnauthorizedException
        ConversationResponse conv = conversationService.getOrCreatePrivateConversation(
                alice.getId(), new CreatePrivateConversationRequest(bob.getId()));
        conversationService.respondToRequest(conv.id(), bob.getId(), true);

        assertThatThrownBy(() -> messageService.sendMessage(conv.id(), alice.getId(),
                new SendMessageRequest("Hello Bob", MessageType.TEXT)))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("User is blocked");

        // 3. Unblock bob -> message succeeds
        userBlockService.unblockUser(alice, bob.getId());
        assertThat(userBlockService.isBlocked(alice.getId(), bob.getId())).isFalse();

        MessageResponse msg = messageService.sendMessage(conv.id(), alice.getId(),
                new SendMessageRequest("Hello Bob after unblock", MessageType.TEXT));
        assertThat(msg.content()).contains("Hello Bob after unblock");
    }

    @Test
    @DisplayName("Toggling message reactions and replying to messages")
    void reactionsAndQuotedRepliesEndToEnd() {
        ConversationResponse conv = conversationService.getOrCreatePrivateConversation(
                alice.getId(), new CreatePrivateConversationRequest(bob.getId()));
        conversationService.respondToRequest(conv.id(), bob.getId(), true);

        // 1. Send original message
        MessageResponse origMsg = messageService.sendMessage(conv.id(), alice.getId(),
                new SendMessageRequest("Original message to reply to", MessageType.TEXT));

        // 2. React with ❤️
        List<MessageReactionResponse> reactions = reactionService.toggleReaction(bob, origMsg.id(), "❤️");
        assertThat(reactions).hasSize(1);
        assertThat(reactions.get(0).emoji()).isEqualTo("❤️");
        assertThat(reactions.get(0).userId()).isEqualTo(bob.getId());

        // 3. Send reply referencing origMsg.id
        MessageResponse replyMsg = messageService.sendMessage(conv.id(), bob.getId(),
                new SendMessageRequest("This is my reply", MessageType.TEXT, false, null, null, null, null, null, origMsg.id()));

        assertThat(replyMsg.replyToMessage()).isNotNull();
        assertThat(replyMsg.replyToMessage().id()).isEqualTo(origMsg.id());
        assertThat(replyMsg.replyToMessage().content()).isEqualTo("Original message to reply to");

        // 4. Toggle reaction off (same emoji)
        List<MessageReactionResponse> clearedReactions = reactionService.toggleReaction(bob, origMsg.id(), "❤️");
        assertThat(clearedReactions).isEmpty();
    }

    private static class RecordingMessagingTemplate extends SimpMessagingTemplate {
        RecordingMessagingTemplate() {
            super((MessageChannel) (message, timeout) -> true);
        }
    }
}
