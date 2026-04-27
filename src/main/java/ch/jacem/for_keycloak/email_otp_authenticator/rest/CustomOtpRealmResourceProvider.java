package ch.jacem.for_keycloak.email_otp_authenticator.rest;

import org.keycloak.models.KeycloakSession;
import org.keycloak.services.resource.RealmResourceProvider;

public class CustomOtpRealmResourceProvider implements RealmResourceProvider {
    private final KeycloakSession session;
    private final PasswordResetOtpStore store;

    public CustomOtpRealmResourceProvider(KeycloakSession session, PasswordResetOtpStore store) {
        this.session = session;
        this.store = store;
    }

    @Override
    public Object getResource() {
        return new PasswordResetOtpResource(session, store);
    }

    @Override
    public void close() {
    }
}
