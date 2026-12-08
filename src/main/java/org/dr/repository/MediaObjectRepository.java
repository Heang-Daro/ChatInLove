package org.dr.repository;

import org.dr.model.MediaObject;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface MediaObjectRepository extends JpaRepository<MediaObject, String> {
    Optional<MediaObject> findByUploadSessionId(String uploadSessionId);
}
