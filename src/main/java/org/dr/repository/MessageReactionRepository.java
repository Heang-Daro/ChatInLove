package org.dr.repository;

import org.dr.model.MessageReaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MessageReactionRepository extends JpaRepository<MessageReaction, String> {

    @Query("SELECT mr FROM MessageReaction mr JOIN FETCH mr.user WHERE mr.message.id = :messageId ORDER BY mr.createdAt ASC")
    List<MessageReaction> findByMessageIdWithUser(@Param("messageId") String messageId);

    @Query("SELECT mr FROM MessageReaction mr JOIN FETCH mr.user WHERE mr.message.id IN :messageIds ORDER BY mr.createdAt ASC")
    List<MessageReaction> findByMessageIdInWithUser(@Param("messageIds") List<String> messageIds);

    Optional<MessageReaction> findByMessageIdAndUserId(String messageId, String userId);

    void deleteByMessageIdAndUserId(String messageId, String userId);
}
