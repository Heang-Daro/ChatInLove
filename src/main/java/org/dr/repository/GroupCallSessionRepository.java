package org.dr.repository;

import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallSessionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GroupCallSessionRepository extends JpaRepository<GroupCallSession, String> {

    Optional<GroupCallSession> findFirstByConversationIdAndStatusOrderByCreatedAtDesc(
            String conversationId, CallSessionStatus status);

    List<GroupCallSession> findByConversationIdAndStatus(
            String conversationId, CallSessionStatus status);

    @Query("SELECT g FROM GroupCallSession g WHERE g.status IN :openStatuses " +
            "AND (g.callerId = :userId OR :userId MEMBER OF g.activeParticipantIds) " +
            "ORDER BY g.createdAt DESC")
    List<GroupCallSession> findOpenByUserId(@Param("userId") String userId,
                                            @Param("openStatuses") List<CallSessionStatus> openStatuses);
}
