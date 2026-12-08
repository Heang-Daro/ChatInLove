package org.dr.controller;

import lombok.RequiredArgsConstructor;
import org.dr.model.User;
import org.dr.service.FileService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@RestController
@RequiredArgsConstructor
public class FileController {

    private final FileService fileService;

    @PostMapping("/api/files/upload")
    public ResponseEntity<FileService.UploadResult> uploadFile(
            @AuthenticationPrincipal User user,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "isEncrypted", required = false, defaultValue = "false") boolean isEncrypted,
            @RequestParam(value = "fileHash", required = false) String fileHash,
            @RequestParam(value = "conversationId", required = false) String conversationId) {
        if (isEncrypted && user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            String uploaderId = user != null ? user.getId() : null;
            FileService.UploadResult result = fileService.upload(file, uploaderId, isEncrypted, fileHash, conversationId);
            return ResponseEntity.ok(result);
        } catch (IOException e) {
            return ResponseEntity.internalServerError().build();
        }
    }
}
