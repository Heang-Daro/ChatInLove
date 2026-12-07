package org.dr.repository;

import jakarta.persistence.LockModeType;
import org.dr.model.User;
import org.dr.model.enums.UserRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, String> {
    Optional<User> findByEmail(String email);
    Optional<User> findByAuthProviderAndProviderId(String authProvider, String providerId);
    Optional<User> findByShareToken(String shareToken);
    Optional<User> findFirstByUsernameIgnoreCase(String username);
    boolean existsByShareToken(String shareToken);
    boolean existsByEmail(String email);
    boolean existsByEmailAndIdNot(String email, String id);
    boolean existsByUsernameIgnoreCase(String username);
    List<User> findByUsernameContainingIgnoreCase(String username);
    List<User> findByEmailEndingWithIgnoreCase(String suffix);
    List<User> findByRole(UserRole role);
    long countByRole(UserRole role);

    @Modifying
    @Query("UPDATE User u SET u.profileImageUrl = :url, u.updatedAt = :updatedAt WHERE u.id = :id")
    void updateProfileImageUrl(@Param("id") String id, @Param("url") String url,
                               @Param("updatedAt") Instant updatedAt);

    @Modifying
    @Query("UPDATE User u SET u.foregroundImageUrl = :url, u.updatedAt = :updatedAt WHERE u.id = :id")
    void updateForegroundImageUrl(@Param("id") String id, @Param("url") String url,
                                  @Param("updatedAt") Instant updatedAt);

    /**
     * Row-level lock (SELECT ... FOR UPDATE) on the given users, always in id order so that two
     * transactions locking the same pair can never deadlock. The lock is held until the CURRENT
     * transaction commits or rolls back, which is what makes the "is user busy?" check + insert
     * in CallPolicyService safe across threads and across application instances.
     * Must be called inside a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id IN :ids ORDER BY u.id")
    List<User> lockByIds(@Param("ids") Collection<String> ids);
}