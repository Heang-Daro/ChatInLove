package org.dr.service.auth;

/**
 * Bridge implementor for authentication providers (e.g. LOCAL, GOOGLE).
 * Decouples credential verification and account provisioning from session/JWT issuance.
 */
public interface AuthProviderBridge {
    String providerName();
    AuthOutcome authenticate(AuthCommand command);
}
