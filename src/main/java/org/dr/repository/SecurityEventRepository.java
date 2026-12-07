package org.dr.repository;

import org.dr.model.SecurityEvent;
import org.dr.model.enums.SecuritySeverity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface SecurityEventRepository extends JpaRepository<SecurityEvent, String> {

    List<SecurityEvent> findAllByOrderByCreatedAtDesc(Pageable pageable);

    long countByCreatedAtAfter(Instant since);

    long countBySeverityInAndCreatedAtAfter(List<SecuritySeverity> severities, Instant since);

    @Query("SELECT e.ipAddress, COUNT(e) FROM SecurityEvent e " +
           "WHERE e.ipAddress IS NOT NULL AND e.createdAt >= :since " +
           "GROUP BY e.ipAddress ORDER BY COUNT(e) DESC")
    List<Object[]> findTopOffendingIpsSince(@Param("since") Instant since, Pageable pageable);
}
