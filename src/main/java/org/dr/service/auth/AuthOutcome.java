package org.dr.service.auth;

import org.dr.model.User;

public record AuthOutcome(
        User user,
        boolean isNewUser
) {
}
