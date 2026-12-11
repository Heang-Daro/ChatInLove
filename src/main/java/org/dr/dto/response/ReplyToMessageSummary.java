package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.MessageType;

@Builder
public record ReplyToMessageSummary(
        String id,
        String senderId,
        String senderUsername,
        MessageType type,
        String content,
        boolean isEncrypted
) {}
