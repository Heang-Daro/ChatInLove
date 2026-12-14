package org.dr.repository;

import org.dr.model.Bot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BotRepository extends JpaRepository<Bot, String> {

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.botTokenHash = :tokenHash")
    Optional<Bot> findByBotTokenHashWithUser(@Param("tokenHash") String tokenHash);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.botUser.id = :botUserId")
    Optional<Bot> findByBotUserIdWithUser(@Param("botUserId") String botUserId);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.botUser.id IN :botUserIds")
    List<Bot> findByBotUserIdInWithUser(@Param("botUserIds") List<String> botUserIds);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.id = :botId")
    Optional<Bot> findByIdWithUser(@Param("botId") String botId);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.botUser.ownerId = :ownerId ORDER BY b.createdAt DESC")
    List<Bot> findByOwnerIdOrderByCreatedAtDesc(@Param("ownerId") String ownerId);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE LOWER(b.botUser.username) = LOWER(:username)")
    Optional<Bot> findByBotUsernameIgnoreCase(@Param("username") String username);

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.isSystem = true")
    Optional<Bot> findByIsSystemTrueWithUser();

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.isOfficial = true ORDER BY b.createdAt ASC")
    List<Bot> findAllByIsOfficialTrueWithUser();

    @Query("SELECT b FROM Bot b JOIN FETCH b.botUser WHERE b.isFeatured = true AND b.isActive = true ORDER BY b.name ASC")
    List<Bot> findFeaturedActiveBotsWithUser();

    default Optional<Bot> findByIsOfficialTrueWithUser() {
        return findAllByIsOfficialTrueWithUser().stream().findFirst();
    }

    boolean existsByBotTokenHash(String botTokenHash);
}
