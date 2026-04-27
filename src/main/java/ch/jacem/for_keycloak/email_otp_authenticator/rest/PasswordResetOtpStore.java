package ch.jacem.for_keycloak.email_otp_authenticator.rest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Development-only in-memory storage. This is not production-ready because data
 * is lost on restart and is not shared across clustered Keycloak nodes.
 */
public class PasswordResetOtpStore {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int SALT_BYTES = 32;

    private final Map<String, OtpRecord> otps = new ConcurrentHashMap<>();
    private final Map<String, ResetTokenRecord> resetTokens = new ConcurrentHashMap<>();

    public void storeOtp(String realmId, String email, String otp, long expiresAtEpochSecond, int maxAttempts) {
        byte[] salt = randomBytes(SALT_BYTES);
        otps.put(key(realmId, email), new OtpRecord(salt, hash(salt, realmId, email, "otp", otp), expiresAtEpochSecond, maxAttempts));
    }

    public OtpValidationResult validateOtp(String realmId, String email, String otp, long nowEpochSecond) {
        String key = key(realmId, email);
        OtpRecord record = otps.get(key);
        if (record == null || record.isExpired(nowEpochSecond) || record.attempts >= record.maxAttempts) {
            otps.remove(key);
            return OtpValidationResult.INVALID;
        }

        synchronized (record) {
            if (record.isExpired(nowEpochSecond) || record.attempts >= record.maxAttempts) {
                otps.remove(key);
                return OtpValidationResult.INVALID;
            }

            record.attempts++;
            byte[] candidateHash = hash(record.salt, realmId, email, "otp", otp);
            boolean valid = MessageDigest.isEqual(record.hash, candidateHash);
            Arrays.fill(candidateHash, (byte) 0);

            if (!valid) {
                if (record.attempts >= record.maxAttempts) {
                    otps.remove(key);
                }
                return OtpValidationResult.INVALID;
            }
        }

        otps.remove(key);
        return OtpValidationResult.VALID;
    }

    public void storeResetToken(String realmId, String email, String resetToken, long expiresAtEpochSecond) {
        byte[] salt = randomBytes(SALT_BYTES);
        resetTokens.put(key(realmId, email), new ResetTokenRecord(salt, hash(salt, realmId, email, "reset-token", resetToken), expiresAtEpochSecond));
    }

    public boolean validateResetToken(String realmId, String email, String resetToken, long nowEpochSecond) {
        String key = key(realmId, email);
        ResetTokenRecord record = resetTokens.get(key);
        if (record == null || record.isExpired(nowEpochSecond)) {
            resetTokens.remove(key);
            return false;
        }

        byte[] candidateHash = hash(record.salt, realmId, email, "reset-token", resetToken);
        boolean valid = MessageDigest.isEqual(record.hash, candidateHash);
        Arrays.fill(candidateHash, (byte) 0);

        return valid;
    }

    public void removeResetToken(String realmId, String email) {
        resetTokens.remove(key(realmId, email));
    }

    public void cleanupExpired(long nowEpochSecond) {
        removeExpired(otps, nowEpochSecond);
        removeExpired(resetTokens, nowEpochSecond);
    }

    public void clear() {
        otps.clear();
        resetTokens.clear();
    }

    public static String generateNumericOtp(int digits) {
        int bound = (int) Math.pow(10, digits);
        int value = SECURE_RANDOM.nextInt(bound);
        return String.format("%0" + digits + "d", value);
    }

    public static String generateResetToken() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
    }

    private static byte[] hash(byte[] salt, String realmId, String email, String purpose, String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            digest.update(realmId.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) ':');
            digest.update(normalizeEmail(email).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) ':');
            digest.update(purpose.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) ':');
            digest.update(secret.getBytes(StandardCharsets.UTF_8));
            return digest.digest();
        } catch (Exception e) {
            throw new IllegalStateException("Could not hash password reset secret", e);
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        SECURE_RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String key(String realmId, String email) {
        return realmId + ":" + normalizeEmail(email);
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    private static <T extends ExpiringRecord> void removeExpired(Map<String, T> records, long nowEpochSecond) {
        Iterator<Map.Entry<String, T>> iterator = records.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().isExpired(nowEpochSecond)) {
                iterator.remove();
            }
        }
    }

    public enum OtpValidationResult {
        VALID,
        INVALID
    }

    private interface ExpiringRecord {
        boolean isExpired(long nowEpochSecond);
    }

    private static class OtpRecord implements ExpiringRecord {
        private final byte[] salt;
        private final byte[] hash;
        private final long expiresAtEpochSecond;
        private final int maxAttempts;
        private int attempts;

        private OtpRecord(byte[] salt, byte[] hash, long expiresAtEpochSecond, int maxAttempts) {
            this.salt = salt;
            this.hash = hash;
            this.expiresAtEpochSecond = expiresAtEpochSecond;
            this.maxAttempts = maxAttempts;
        }

        @Override
        public boolean isExpired(long nowEpochSecond) {
            return nowEpochSecond >= expiresAtEpochSecond;
        }
    }

    private static class ResetTokenRecord implements ExpiringRecord {
        private final byte[] salt;
        private final byte[] hash;
        private final long expiresAtEpochSecond;

        private ResetTokenRecord(byte[] salt, byte[] hash, long expiresAtEpochSecond) {
            this.salt = salt;
            this.hash = hash;
            this.expiresAtEpochSecond = expiresAtEpochSecond;
        }

        @Override
        public boolean isExpired(long nowEpochSecond) {
            return nowEpochSecond >= expiresAtEpochSecond;
        }
    }
}
