package org.dr.repository;

import org.dr.model.UserGitHubConnection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface UserGitHubConnectionRepository extends JpaRepository<UserGitHubConnection, String> {
    Optional<UserGitHubConnection> findByUserId(String userId);
    void deleteByUserId(String userId);
}
