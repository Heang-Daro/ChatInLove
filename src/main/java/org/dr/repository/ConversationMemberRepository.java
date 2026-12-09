package org.dr.repository;

import org.dr.model.ConversationMember;
import org.dr.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ConversationMemberRepository extends JpaRepository<ConversationMember, String> {
    Optional<ConversationMember> findByConversationIdAndUserId(String conversationId, String userId);

    List<ConversationMember> findByConversationIdAndLeftAtIsNull(String conversationId);

    List<ConversationMember> findByUserIdAndLeftAtIsNull(String userId);

    boolean existsByConversationIdAndUserIdAndLeftAtIsNull(String conversationId, String userId);

    @Query("""
            SELECT COUNT(m1) > 0
            FROM ConversationMember m1
            JOIN ConversationMember m2 ON m1.conversation.id = m2.conversation.id
            WHERE m1.user.id = :userA
              AND m1.leftAt IS NULL
              AND m2.user.id = :userB
              AND m2.leftAt IS NULL
              AND (m1.conversation.status IS NULL
                   OR m1.conversation.status <> org.dr.model.enums.ConversationStatus.REJECTED)
            """)
    boolean existsSharedActiveConversation(
            @Param("userA") String userA,
            @Param("userB") String userB);

    @Query("""
            SELECT COUNT(m1) > 0
            FROM ConversationMember m1
            JOIN ConversationMember m2 ON m1.conversation.id = m2.conversation.id
            WHERE m1.user.id = :userA
              AND m1.leftAt IS NULL
              AND m2.user.id = :userB
              AND m2.leftAt IS NULL
              AND m1.conversation.status = org.dr.model.enums.ConversationStatus.ACCEPTED
            """)
    boolean existsSharedAcceptedConversation(
            @Param("userA") String userA,
            @Param("userB") String userB);

    /**
     * All active members of the given conversations - with their user.
     *
     * <p>The {@code JOIN FETCH cm.user} is essential: without it every member
     * of every conversation would trigger its own SELECT for the user proxy
     * (the classic N+1). One query now replaces dozens of them.
     */
    @Query("SELECT cm FROM ConversationMember cm JOIN FETCH cm.user WHERE cm.conversation.id IN :conversationIds AND cm.leftAt IS NULL")
    List<ConversationMember> findActiveMembersWithUser(
            @Param("conversationIds") List<String> conversationIds);

    /**
     * The active members of a single conversation - with their user (no N+1).
     */
    @Query("SELECT cm FROM ConversationMember cm JOIN FETCH cm.user WHERE cm.conversation.id = :conversationId AND cm.leftAt IS NULL")
    List<ConversationMember> findActiveMembersWithUserOfConversation(
            @Param("conversationId") String conversationId);

    @Query("SELECT cm FROM ConversationMember cm JOIN FETCH cm.conversation WHERE cm.user.id = :userId")
    List<ConversationMember> findByUserIdWithConversation(@Param("userId") String userId);

    @Modifying
    @Query("DELETE FROM ConversationMember cm WHERE cm.conversation.id = :conversationId")
    void deleteByConversationId(@Param("conversationId") String conversationId);

    @Modifying
    @Query("DELETE FROM ConversationMember cm WHERE cm.user.id = :userId")
    void deleteByUserId(@Param("userId") String userId);
}
