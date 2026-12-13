package org.dr.repository;

import org.dr.model.DeviceSession;
import org.dr.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface DeviceSessionRepository extends JpaRepository<DeviceSession, String> {
    List<DeviceSession> findByUserAndRevokedFalse(User user);

    List<DeviceSession> findByUserAndRevokedFalseAndExpiresAtAfter(User user, Instant now);

    Optional<DeviceSession> findByUserAndIdAndRevokedFalse(User user, String sessionId);

    @Query("SELECT DISTINCT ds.fcmToken FROM DeviceSession ds " +
           "WHERE ds.user.id = :userId AND ds.revoked = false AND ds.expiresAt > :now " +
           "AND ds.fcmToken IS NOT NULL AND ds.fcmToken <> ''")
    List<String> findActiveFcmTokensByUserId(@Param("userId") String userId, @Param("now") Instant now);

    @Query("SELECT DISTINCT ds.fcmToken FROM DeviceSession ds " +
           "WHERE ds.user.id = :userId AND ds.id <> :excludedSessionId " +
           "AND ds.revoked = false AND ds.expiresAt > :now " +
           "AND ds.fcmToken IS NOT NULL AND ds.fcmToken <> ''")
    List<String> findActiveFcmTokensByUserIdExcludingSession(
            @Param("userId") String userId,
            @Param("excludedSessionId") String excludedSessionId,
            @Param("now") Instant now);

    void deleteByExpiresAtBefore(Instant now);
}
