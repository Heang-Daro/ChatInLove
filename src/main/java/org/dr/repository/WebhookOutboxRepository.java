package org.dr.repository;

import org.dr.model.WebhookOutbox;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface WebhookOutboxRepository extends JpaRepository<WebhookOutbox, String> {

    @Query(value = "SELECT * FROM webhook_outbox WHERE status = 'PENDING' AND next_retry_at <= :now ORDER BY next_retry_at ASC LIMIT :limit FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<WebhookOutbox> lockAndFetchPendingNative(@Param("now") Instant now, @Param("limit") int limit);

    @Query("SELECT w FROM WebhookOutbox w WHERE w.status = :status AND w.nextRetryAt <= :now ORDER BY w.nextRetryAt ASC")
    List<WebhookOutbox> findPendingForRetryJpa(@Param("now") Instant now, @Param("status") WebhookOutbox.OutboxStatus status, Pageable pageable);
}
