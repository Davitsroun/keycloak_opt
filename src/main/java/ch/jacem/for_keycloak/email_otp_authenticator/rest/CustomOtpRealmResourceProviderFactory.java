package ch.jacem.for_keycloak.email_otp_authenticator.rest;

import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.services.resource.RealmResourceProvider;
import org.keycloak.services.resource.RealmResourceProviderFactory;

public class CustomOtpRealmResourceProviderFactory implements RealmResourceProviderFactory {
    public static final String PROVIDER_ID = "custom-otp";

    private final PasswordResetOtpStore store = new PasswordResetOtpStore();

    @Override
    public RealmResourceProvider create(KeycloakSession session) {
        return new CustomOtpRealmResourceProvider(session, store);
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
        store.clear();
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }
}
