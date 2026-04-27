package ch.jacem.for_keycloak.email_otp_authenticator.rest;

import ch.jacem.for_keycloak.email_otp_authenticator.EmailOTPFormAuthenticator;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.OPTIONS;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserCredentialModel;
import org.keycloak.models.UserModel;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class PasswordResetOtpResource {
    private static final Logger logger = Logger.getLogger(PasswordResetOtpResource.class);

    private static final int OTP_DIGITS = 6;
    private static final int OTP_TTL_SECONDS = 600;
    private static final int RESET_TOKEN_TTL_SECONDS = 600;
    private static final int MAX_OTP_ATTEMPTS = 5;
    private static final String CORS_ALLOWED_ORIGINS_PROPERTY = "custom.otp.cors.allowed.origins";
    private static final String CORS_ALLOWED_ORIGINS_ENV = "CUSTOM_OTP_CORS_ALLOWED_ORIGINS";
    private static final String DEFAULT_ALLOWED_ORIGINS = "*";

    private final KeycloakSession session;
    private final PasswordResetOtpStore store;

    public PasswordResetOtpResource(KeycloakSession session, PasswordResetOtpStore store) {
        this.session = session;
        this.store = store;
    }

    @POST
    @Path("password-reset/send")
    public Response sendOtp(SendOtpRequest request) {
        long now = now();
        store.cleanupExpired(now);

        RealmModel realm = session.getContext().getRealm();
        String email = normalizeEmail(request == null ? null : request.email);
        if (email.isEmpty()) {
            return success();
        }

        UserModel user = findEnabledUserByEmail(realm, email);
        if (user == null) {
            return success();
        }

        try {
            String otp = PasswordResetOtpStore.generateNumericOtp(OTP_DIGITS);
            store.storeOtp(realm.getId(), email, otp, now + OTP_TTL_SECONDS, MAX_OTP_ATTEMPTS);
            sendOtpEmail(realm, user, otp);
        } catch (Exception e) {
            logger.error("Failed to send password reset OTP email", e);
        }

        return success();
    }

    @POST
    @Path("password-reset/verify")
    public Response verifyOtp(VerifyOtpRequest request) {
        long now = now();
        store.cleanupExpired(now);

        RealmModel realm = session.getContext().getRealm();
        String email = normalizeEmail(request == null ? null : request.email);
        String otp = request == null ? null : request.otp;
        if (email.isEmpty() || otp == null || otp.isEmpty()) {
            return invalidOtp();
        }

        UserModel user = findEnabledUserByEmail(realm, email);
        if (user == null || store.validateOtp(realm.getId(), email, otp, now) != PasswordResetOtpStore.OtpValidationResult.VALID) {
            return invalidOtp();
        }

        String resetToken = PasswordResetOtpStore.generateResetToken();
        store.storeResetToken(realm.getId(), email, resetToken, now + RESET_TOKEN_TTL_SECONDS);

        return withCors(Response.ok(new VerifyOtpResponse(true, resetToken)));
    }

    @POST
    @Path("password-reset/confirm")
    public Response confirmPassword(ConfirmPasswordRequest request) {
        long now = now();
        store.cleanupExpired(now);

        RealmModel realm = session.getContext().getRealm();
        String email = normalizeEmail(request == null ? null : request.email);
        String resetToken = request == null ? null : request.resetToken;
        String password = request == null ? null : request.password;

        if (email.isEmpty() || resetToken == null || resetToken.isEmpty() || password == null || password.isEmpty()) {
            return invalidResetToken();
        }

        if (!store.validateResetToken(realm.getId(), email, resetToken, now)) {
            return invalidResetToken();
        }

        UserModel user = findEnabledUserByEmail(realm, email);
        if (user == null) {
            return invalidResetToken();
        }

        try {
            user.credentialManager().updateCredential(UserCredentialModel.password(password, false));
            store.removeResetToken(realm.getId(), email);
        } catch (Exception e) {
            logger.error("Failed to update password after OTP verification", e);
            return withCors(Response.serverError().entity(new ErrorResponse(false, "Could not update password")));
        }

        return success();
    }

    @OPTIONS
    @Path("password-reset/{path:.*}")
    @Consumes(MediaType.WILDCARD)
    public Response options() {
        return withCors(Response.noContent());
    }

    private UserModel findEnabledUserByEmail(RealmModel realm, String email) {
        try {
            UserModel user = session.users().getUserByEmail(realm, email);
            if (user == null || !user.isEnabled()) {
                return null;
            }
            return user;
        } catch (Exception e) {
            logger.error("Failed to look up user by email for password reset OTP", e);
            return null;
        }
    }

    private void sendOtpEmail(RealmModel realm, UserModel user, String otp) throws Exception {
        Map<String, Object> attributes = new HashMap<String, Object>();
        attributes.put("otp", otp);
        attributes.put("ttl", OTP_TTL_SECONDS);
        attributes.put("ttlMinutes", OTP_TTL_SECONDS / 60);

        session.getProvider(EmailTemplateProvider.class)
            .setRealm(realm)
            .setUser(user)
            .send(
                EmailOTPFormAuthenticator.OTP_EMAIL_SUBJECT_KEY,
                EmailOTPFormAuthenticator.OTP_EMAIL_TEMPLATE_NAME,
                attributes
            );
    }

    private Response success() {
        return withCors(Response.ok(new SuccessResponse(true)));
    }

    private Response invalidOtp() {
        return withCors(Response.status(Response.Status.BAD_REQUEST).entity(new ErrorResponse(false, "Invalid or expired OTP")));
    }

    private Response invalidResetToken() {
        return withCors(Response.status(Response.Status.BAD_REQUEST).entity(new ErrorResponse(false, "Invalid or expired reset token")));
    }

    private Response withCors(Response.ResponseBuilder builder) {
        String origin = session.getContext().getHttpRequest().getHttpHeaders().getHeaderString("Origin");
        String allowedOrigin = resolveAllowedOrigin(origin);
        if (allowedOrigin != null) {
            builder.header("Access-Control-Allow-Origin", allowedOrigin);
            builder.header("Access-Control-Allow-Methods", "POST, OPTIONS");
            builder.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
            builder.header("Vary", "Origin");
            if (!"*".equals(allowedOrigin)) {
                builder.header("Access-Control-Allow-Credentials", "true");
            }
        }
        return builder.build();
    }

    private String resolveAllowedOrigin(String requestOrigin) {
        String configuredOrigins = System.getProperty(CORS_ALLOWED_ORIGINS_PROPERTY);
        if (configuredOrigins == null || configuredOrigins.trim().isEmpty()) {
            configuredOrigins = System.getenv(CORS_ALLOWED_ORIGINS_ENV);
        }
        if (configuredOrigins == null || configuredOrigins.trim().isEmpty()) {
            configuredOrigins = DEFAULT_ALLOWED_ORIGINS;
        }

        if (Arrays.stream(configuredOrigins.split(",")).map(String::trim).anyMatch("*"::equals)) {
            return "*";
        }

        if (requestOrigin == null || requestOrigin.trim().isEmpty()) {
            return null;
        }

        return Arrays.stream(configuredOrigins.split(","))
            .map(String::trim)
            .anyMatch(requestOrigin::equals) ? requestOrigin : null;
    }

    private long now() {
        return Instant.now().getEpochSecond();
    }

    private String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    public static class SendOtpRequest {
        public String email;
    }

    public static class VerifyOtpRequest {
        public String email;
        public String otp;
    }

    public static class ConfirmPasswordRequest {
        public String email;
        public String resetToken;
        public String password;
    }

    public static class SuccessResponse {
        public boolean success;

        public SuccessResponse() {
        }

        public SuccessResponse(boolean success) {
            this.success = success;
        }
    }

    public static class VerifyOtpResponse {
        public boolean success;
        public String resetToken;

        public VerifyOtpResponse() {
        }

        public VerifyOtpResponse(boolean success, String resetToken) {
            this.success = success;
            this.resetToken = resetToken;
        }
    }

    public static class ErrorResponse {
        public boolean success;
        public String error;

        public ErrorResponse() {
        }

        public ErrorResponse(boolean success, String error) {
            this.success = success;
            this.error = error;
        }
    }
}
