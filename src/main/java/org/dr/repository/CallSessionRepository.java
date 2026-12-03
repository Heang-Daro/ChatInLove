package org.dr.repository;

import org.dr.model.CallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface CallSessionRepository extends JpaRepository<CallSession, String> {

    /** Find the most recent active ringing call for a receiver. */
    @Query("SELECT c FROM CallSession c WHERE c.receiverId = :receiverId " +
           "AND c.status = :ringingStatus AND c.expiresAt > :now " +
           "ORDER BY c.createdAt DESC")
    List<CallSession> findPendingForReceiver(@Param("receiverId") String receiverId,
                                              @Param("ringingStatus") CallSessionStatus ringingStatus,
                                              @Param("now") LocalDateTime now);

    /** Find by ID and caller for ownership checks. */
    Optional<CallSession> findByIdAndCallerId(String id, String callerId);

    @Query("SELECT c FROM CallSession c WHERE c.id = :callId AND (c.callerId = :userId OR c.receiverId = :userId)")
    Optional<CallSession> findByIdForParticipant(@Param("callId") String callId,
                                                  @Param("userId") String userId);

    @Query("SELECT c FROM CallSession c WHERE c.id = :callId AND c.status IN :openStatuses")
    Optional<CallSession> findOpenById(@Param("callId") String callId,
                                       @Param("openStatuses") List<CallSessionStatus> openStatuses);

    @Query("SELECT c FROM CallSession c WHERE (c.callerId = :userId OR c.receiverId = :userId) AND c.status IN :openStatuses")
    List<CallSession> findOpenByUserId(@Param("userId") String userId,
                                       @Param("openStatuses") List<CallSessionStatus> openStatuses);

    @Query("SELECT c FROM CallSession c WHERE c.status = :status ORDER BY c.createdAt ASC")
    List<CallSession> findByStatusOrderByCreatedAtAsc(@Param("status") CallSessionStatus status);

    @Query("SELECT c FROM CallSession c WHERE c.status = :status AND c.createdAt <= :cutoff ORDER BY c.createdAt ASC")
    List<CallSession> findByStatusCreatedBefore(@Param("status") CallSessionStatus status,
                                                @Param("cutoff") LocalDateTime cutoff);

    @Query("SELECT c FROM CallSession c WHERE c.status IN :openStatuses")
    List<CallSession> findByStatuses(@Param("openStatuses") List<CallSessionStatus> openStatuses);

    @Query("SELECT c FROM CallSession c WHERE (c.callerId = :userId OR c.receiverId = :userId) " +
           "AND c.status IN :openStatuses ORDER BY c.createdAt DESC")
    List<CallSession> findOpenForUserOrdered(@Param("userId") String userId,
                                             @Param("openStatuses") List<CallSessionStatus> openStatuses);

    @Query("SELECT c FROM CallSession c WHERE c.callerId = :callerId AND c.receiverId = :receiverId " +
            "AND c.status = :status ORDER BY c.createdAt DESC")
    List<CallSession> findPrivateCallsByDirectionAndStatus(@Param("callerId") String callerId,
                                                           @Param("receiverId") String receiverId,
                                                           @Param("status") CallSessionStatus status);

    /**
     * Atomic RINGING -> ACTIVE transition. Returns 1 only for the first request that wins;
     * every later/concurrent accept (second device, retry after cancel/expiry) returns 0.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :activeStatus, c.answeredAt = :answeredAt, " +
           "c.receiverDeviceId = :receiverDeviceId, " +
           "c.callerHeartbeatAt = :answeredAt, c.receiverHeartbeatAt = :answeredAt " +
           "WHERE c.id = :sessionId AND c.receiverId = :receiverId AND c.status = :expectedStatus")
    int markAccepted(@Param("sessionId") String sessionId,
                     @Param("receiverId") String receiverId,
                     @Param("expectedStatus") CallSessionStatus expectedStatus,
                     @Param("activeStatus") CallSessionStatus activeStatus,
                     @Param("answeredAt") LocalDateTime answeredAt,
                     @Param("receiverDeviceId") String receiverDeviceId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :newStatus, c.endedAt = :endedAt, c.endReason = :endReason " +
           "WHERE c.id = :callId AND c.status IN :openStatuses " +
           "AND (:participantId IS NULL OR c.callerId = :participantId OR c.receiverId = :participantId)")
    int endIfOpen(@Param("callId") String callId,
                  @Param("openStatuses") List<CallSessionStatus> openStatuses,
                  @Param("newStatus") CallSessionStatus newStatus,
                  @Param("endReason") CallEndReason endReason,
                  @Param("endedAt") LocalDateTime endedAt,
                  @Param("participantId") String participantId);

    /** System-initiated end (sweepers): no participant check, so no nullable parameter. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :newStatus, c.endedAt = :endedAt, c.endReason = :endReason " +
           "WHERE c.id = :callId AND c.status IN :openStatuses")
    int endOpenById(@Param("callId") String callId,
                    @Param("openStatuses") List<CallSessionStatus> openStatuses,
                    @Param("newStatus") CallSessionStatus newStatus,
                    @Param("endReason") CallEndReason endReason,
                    @Param("endedAt") LocalDateTime endedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :newStatus, c.endedAt = :endedAt, c.endReason = :endReason " +
           "WHERE (c.callerId = :userId OR c.receiverId = :userId) AND c.status IN :openStatuses")
    int endAllOpenForUser(@Param("userId") String userId,
                          @Param("openStatuses") List<CallSessionStatus> openStatuses,
                          @Param("newStatus") CallSessionStatus newStatus,
                          @Param("endReason") CallEndReason endReason,
                          @Param("endedAt") LocalDateTime endedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :newStatus, c.endedAt = :endedAt, c.endReason = :endReason " +
           "WHERE c.status IN :openStatuses")
    int endAllOpen(@Param("openStatuses") List<CallSessionStatus> openStatuses,
                   @Param("newStatus") CallSessionStatus newStatus,
                   @Param("endReason") CallEndReason endReason,
                   @Param("endedAt") LocalDateTime endedAt);

    /** Expire all RINGING calls that have passed their ring window (bulk, no per-row result). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :missedStatus, c.endedAt = :now, c.endReason = :endReason " +
           "WHERE c.status = :ringingStatus AND c.expiresAt <= :now")
    int expireRingingCalls(@Param("ringingStatus") CallSessionStatus ringingStatus,
                           @Param("missedStatus") CallSessionStatus missedStatus,
                           @Param("endReason") CallEndReason endReason,
                           @Param("now") LocalDateTime now);

    /** RINGING calls past their ring window, so the sweeper can notify both sides. */
    @Query("SELECT c FROM CallSession c WHERE c.status = :ringingStatus AND c.expiresAt <= :now")
    List<CallSession> findExpiredRinging(@Param("ringingStatus") CallSessionStatus ringingStatus,
                                         @Param("now") LocalDateTime now);

    /** Per-row RINGING -> MISSED; returns 0 if someone answered/cancelled in the meantime. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.status = :missedStatus, c.endedAt = :now, c.endReason = :endReason " +
           "WHERE c.id = :callId AND c.status = :ringingStatus AND c.expiresAt <= :now")
    int markMissedIfRinging(@Param("callId") String callId,
                            @Param("ringingStatus") CallSessionStatus ringingStatus,
                            @Param("missedStatus") CallSessionStatus missedStatus,
                            @Param("endReason") CallEndReason endReason,
                            @Param("now") LocalDateTime now);

    // ── Heartbeats ────────────────────────────────────────────────────────────

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.callerHeartbeatAt = :now " +
           "WHERE c.id = :callId AND c.callerId = :userId AND c.status = :activeStatus")
    int touchCallerHeartbeat(@Param("callId") String callId,
                             @Param("userId") String userId,
                             @Param("activeStatus") CallSessionStatus activeStatus,
                             @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CallSession c SET c.receiverHeartbeatAt = :now " +
           "WHERE c.id = :callId AND c.receiverId = :userId AND c.status = :activeStatus")
    int touchReceiverHeartbeat(@Param("callId") String callId,
                               @Param("userId") String userId,
                               @Param("activeStatus") CallSessionStatus activeStatus,
                               @Param("now") LocalDateTime now);

    /** ACTIVE calls where EITHER participant has been silent since before the cutoff. */
    @Query("SELECT c FROM CallSession c WHERE c.status = :activeStatus AND (" +
           "COALESCE(c.callerHeartbeatAt, c.answeredAt, c.createdAt) < :cutoff OR " +
           "COALESCE(c.receiverHeartbeatAt, c.answeredAt, c.createdAt) < :cutoff)")
    List<CallSession> findStaleActive(@Param("activeStatus") CallSessionStatus activeStatus,
                                      @Param("cutoff") LocalDateTime cutoff);
}