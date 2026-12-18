package org.dr.repository;

import org.dr.model.UserCodeBridge;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserCodeBridgeRepository extends JpaRepository<UserCodeBridge, String> {
    Optional<UserCodeBridge> findByBridgeTokenHash(String bridgeTokenHash);
    Optional<UserCodeBridge> findFirstByPairingCodeAndStatusOrderByCreatedAtDesc(
            String pairingCode, UserCodeBridge.BridgeStatus status);
    List<UserCodeBridge> findByUserIdAndStatusOrderByUpdatedAtDesc(
            String userId, UserCodeBridge.BridgeStatus status);
}
