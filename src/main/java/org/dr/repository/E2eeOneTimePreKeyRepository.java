package org.dr.repository;

import org.dr.model.E2eeOneTimePreKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface E2eeOneTimePreKeyRepository extends JpaRepository<E2eeOneTimePreKey, String> {
    Optional<E2eeOneTimePreKey> findFirstByUserIdOrderByCreatedAtAsc(String userId);
    long countByUserId(String userId);
    void deleteByUserId(String userId);
}
