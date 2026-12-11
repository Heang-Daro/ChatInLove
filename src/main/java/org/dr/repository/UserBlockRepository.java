package org.dr.repository;

import org.dr.model.UserBlock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserBlockRepository extends JpaRepository<UserBlock, String> {

    @Query("SELECT ub FROM UserBlock ub JOIN FETCH ub.blocked WHERE ub.blocker.id = :blockerId ORDER BY ub.createdAt DESC")
    List<UserBlock> findByBlockerIdWithBlocked(@Param("blockerId") String blockerId);

    Optional<UserBlock> findByBlockerIdAndBlockedId(String blockerId, String blockedId);

    boolean existsByBlockerIdAndBlockedId(String blockerId, String blockedId);

    @Query("SELECT COUNT(ub) > 0 FROM UserBlock ub WHERE (ub.blocker.id = :u1 AND ub.blocked.id = :u2) OR (ub.blocker.id = :u2 AND ub.blocked.id = :u1)")
    boolean isBlockRelationBetween(@Param("u1") String u1, @Param("u2") String u2);

    void deleteByBlockerIdAndBlockedId(String blockerId, String blockedId);
}
