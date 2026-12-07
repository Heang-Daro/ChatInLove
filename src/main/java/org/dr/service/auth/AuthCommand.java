package org.dr.service.auth;

import org.dr.dto.request.DeviceLocationRequest;

public record AuthCommand(
        String provider,
        boolean registration,
        String email,
        String password,
        String username,
        String idToken,
        DeviceLocationRequest location
) {
    public String resolvedProvider() {
        return (provider == null || provider.isBlank()) ? "LOCAL" : provider.trim().toUpperCase();
    }
}
