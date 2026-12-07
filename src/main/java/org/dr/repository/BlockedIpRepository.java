package org.dr.repository;

import org.dr.model.BlockedIp;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BlockedIpRepository extends JpaRepository<BlockedIp, String> {
    Optional<BlockedIp> findByIpAddress(String ipAddress);
    List<BlockedIp> findByActiveTrueOrderByBlockedAtDesc();
}
