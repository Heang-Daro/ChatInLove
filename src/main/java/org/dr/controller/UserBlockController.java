package org.dr.controller;

import lombok.RequiredArgsConstructor;
import org.dr.dto.response.UserBlockResponse;
import org.dr.model.User;
import org.dr.service.UserBlockService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/users/block")
@RequiredArgsConstructor
public class UserBlockController {

    private final UserBlockService userBlockService;

    @PostMapping("/{targetUserId}")
    public ResponseEntity<UserBlockResponse> blockUser(
            @AuthenticationPrincipal User currentUser,
            @PathVariable String targetUserId) {
        UserBlockResponse response = userBlockService.blockUser(currentUser, targetUserId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/{targetUserId}")
    public ResponseEntity<Void> unblockUser(
            @AuthenticationPrincipal User currentUser,
            @PathVariable String targetUserId) {
        userBlockService.unblockUser(currentUser, targetUserId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public ResponseEntity<List<UserBlockResponse>> getBlockedUsers(
            @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(userBlockService.getBlockedUsers(currentUser));
    }

    @GetMapping("/{targetUserId}/status")
    public ResponseEntity<Map<String, Boolean>> getBlockStatus(
            @AuthenticationPrincipal User currentUser,
            @PathVariable String targetUserId) {
        boolean isBlockedByMe = userBlockService.isBlockedBy(currentUser.getId(), targetUserId);
        boolean isBlockedByTarget = userBlockService.isBlockedBy(targetUserId, currentUser.getId());
        return ResponseEntity.ok(Map.of(
                "isBlockedByMe", isBlockedByMe,
                "isBlockedByTarget", isBlockedByTarget,
                "isBlocked", isBlockedByMe || isBlockedByTarget
        ));
    }
}
