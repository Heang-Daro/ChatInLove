package org.dr.repository;

import org.dr.model.LiveLocationSession;
import org.dr.model.enums.LiveLocationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface LiveLocationSessionRepository extends JpaRepository<LiveLocationSession, String> {

    List<LiveLocationSession> findByConversationIdAndStatusAndExpiresAtAfterOrderByStartedAtDesc(
            String conversationId, LiveLocationStatus status, Instant now);

    List<LiveLocationSession> findByConversationIdAndUserIdAndStatus(
            String conversationId, String userId, LiveLocationStatus status);

    List<LiveLocationSession> findByStatusAndExpiresAtLessThanEqual(
            LiveLocationStatus status, Instant now);
}
