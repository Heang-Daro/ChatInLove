package org.dr.repository;

import org.dr.model.UserE2eeKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserE2eeKeyRepository extends JpaRepository<UserE2eeKey, String> {
    Optional<UserE2eeKey> findByUserId(String userId);
    List<UserE2eeKey> findByUserIdIn(Collection<String> userIds);
}
