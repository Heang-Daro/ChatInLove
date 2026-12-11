package org.dr.controller;

import lombok.RequiredArgsConstructor;
import org.dr.dto.response.MessageReactionResponse;
import org.dr.model.User;
import org.dr.service.MessageReactionService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/conversations/messages")
@RequiredArgsConstructor
public class MessageReactionController {

    private final MessageReactionService messageReactionService;

    @PostMapping("/{messageId}/reactions")
    public ResponseEntity<List<MessageReactionResponse>> toggleReaction(
            @AuthenticationPrincipal User currentUser,
            @PathVariable String messageId,
            @RequestBody Map<String, String> body) {
        String emoji = body.get("emoji");
        List<MessageReactionResponse> reactions = messageReactionService.toggleReaction(currentUser, messageId, emoji);
        return ResponseEntity.ok(reactions);
    }

    @GetMapping("/{messageId}/reactions")
    public ResponseEntity<List<MessageReactionResponse>> getReactions(
            @PathVariable String messageId) {
        return ResponseEntity.ok(messageReactionService.getMessageReactions(messageId));
    }
}
