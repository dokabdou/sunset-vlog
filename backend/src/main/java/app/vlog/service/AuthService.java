package app.vlog.service;

import app.vlog.config.VlogConfig;
import app.vlog.dto.AuthDtos.ChangePasswordRequest;
import app.vlog.dto.AuthDtos.LoginRequest;
import app.vlog.dto.AuthDtos.LoginResponse;
import app.vlog.dto.AuthDtos.MeResponse;
import app.vlog.entity.AdminCredential;
import app.vlog.entity.AuthSession;
import app.vlog.web.ApiException;
import at.favre.lib.crypto.bcrypt.BCrypt;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Single-admin authentication.
 *
 * <p>Passwords are hashed with BCrypt (cost 12); sessions are random 256-bit
 * tokens whose SHA-256 hash is the only thing written to the database.</p>
 */
@ApplicationScoped
public class AuthService {

    private static final Logger LOG = Logger.getLogger(AuthService.class);
    private static final int BCRYPT_COST = 12;
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(2);
    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    VlogConfig config;

    /** Creates the admin account on first start. */
    @Transactional
    void onStart(@Observes StartupEvent event) {
        try {
            AdminCredential credential = AdminCredential.single();
            if (credential == null) {
                String username = config.admin().username();
                String password = config.admin().password();
                credential = new AdminCredential();
                credential.username = username;
                credential.passwordHash = hashPassword(password);
                credential.mustChangePassword = "changeme".equals(password);
                credential.persist();
                LOG.infof("Created administrator '%s'. %s", username,
                        credential.mustChangePassword
                                ? "Using the bootstrap password 'changeme' - change it in Settings after logging in."
                                : "Password taken from vlog.admin.password.");
            }
            cleanupSessions();
        } catch (RuntimeException e) {
            // Never let maintenance prevent the application from starting.
            LOG.warnf(e, "Startup housekeeping failed");
        }
    }

    // ------------------------------------------------------------------
    // Login / logout
    // ------------------------------------------------------------------

    @Transactional
    public LoginResponse login(LoginRequest request, String userAgent) {
        AdminCredential credential = AdminCredential.single();
        if (credential == null) {
            throw ApiException.unauthorized("No administrator account is configured");
        }
        Instant now = Instant.now();
        if (credential.lockedUntil != null && credential.lockedUntil.isAfter(now)) {
            long seconds = Duration.between(now, credential.lockedUntil).toSeconds();
            throw new ApiException(429, "Too many failed attempts. Try again in " + Math.max(seconds, 1) + "s.");
        }
        boolean usernameMatches = credential.username.equalsIgnoreCase(request.username().trim());
        boolean passwordMatches = BCrypt.verifyer()
                .verify(request.password().toCharArray(), credential.passwordHash).verified;
        if (!usernameMatches || !passwordMatches) {
            credential.failedAttempts++;
            if (credential.failedAttempts >= MAX_FAILED_ATTEMPTS) {
                credential.lockedUntil = now.plus(LOCK_DURATION);
                credential.failedAttempts = 0;
                LOG.warnf("Admin login locked for %s after repeated failures", LOCK_DURATION);
            }
            throw ApiException.unauthorized("Invalid username or password");
        }
        credential.failedAttempts = 0;
        credential.lockedUntil = null;
        return newSession(credential, userAgent);
    }

    @Transactional
    public LoginResponse newSession(AdminCredential credential, String userAgent) {
        String token = generateToken();
        AuthSession session = new AuthSession();
        session.tokenHash = sha256Hex(token);
        session.createdAt = Instant.now();
        session.expiresAt = Instant.now().plus(Duration.ofHours(config.sessionTtlHours()));
        session.lastSeenAt = session.createdAt;
        session.userAgent = userAgent;
        session.persist();
        return new LoginResponse(token, credential.username, session.expiresAt, credential.mustChangePassword);
    }

    @Transactional
    public void logout(String token) {
        if (token != null && !token.isBlank()) {
            AuthSession.delete("tokenHash", sha256Hex(token));
        }
    }

    // ------------------------------------------------------------------
    // Token validation
    // ------------------------------------------------------------------

    /** Returns the live session for a raw token, or {@code null}. */
    @Transactional
    public AuthSession validate(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        AuthSession session = AuthSession.find("tokenHash", sha256Hex(token)).firstResult();
        if (session == null) {
            return null;
        }
        if (session.isExpired()) {
            session.delete();
            return null;
        }
        return session;
    }

    @Transactional
    public MeResponse me(AuthSession session) {
        AdminCredential credential = AdminCredential.single();
        long remaining = Math.max(0, Duration.between(Instant.now(), session.expiresAt).toSeconds());
        return new MeResponse(credential == null ? "admin" : credential.username,
                credential != null && credential.mustChangePassword, session.expiresAt, remaining);
    }

    @Transactional
    public AdminCredential credential() {
        return AdminCredential.single();
    }

    // ------------------------------------------------------------------
    // Password management
    // ------------------------------------------------------------------

    @Transactional
    public LoginResponse changePassword(String currentToken, ChangePasswordRequest request, String userAgent) {
        AdminCredential credential = AdminCredential.single();
        if (credential == null) {
            throw ApiException.unauthorized("No administrator account is configured");
        }
        if (!BCrypt.verifyer().verify(request.currentPassword().toCharArray(), credential.passwordHash).verified) {
            throw ApiException.unauthorized("Current password is not correct");
        }
        if (request.newPassword().length() < 8) {
            throw ApiException.badRequest("New password must be at least 8 characters");
        }
        if (BCrypt.verifyer().verify(request.newPassword().toCharArray(), credential.passwordHash).verified) {
            throw ApiException.badRequest("New password must be different from the current one");
        }
        credential.passwordHash = hashPassword(request.newPassword());
        credential.mustChangePassword = false;
        credential.updatedAt = Instant.now();
        credential.failedAttempts = 0;
        credential.lockedUntil = null;

        // Every existing session is invalidated, then a fresh one is issued.
        logout(currentToken);
        AuthSession.deleteAll();
        LOG.info("Administrator password changed; all sessions revoked.");
        return newSession(credential, userAgent);
    }

    public static String hashPassword(String password) {
        return BCrypt.withDefaults().hashToString(BCRYPT_COST, password.toCharArray());
    }

    public static String sha256Hex(String value) {
        return StorageService.sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Transactional
    void cleanupSessions() {
        long removed = AuthSession.delete("expiresAt < ?1", Instant.now());
        if (removed > 0) {
            LOG.debugf("Removed %d expired sessions", removed);
        }
    }

    /** Used by the scheduler-free maintenance endpoint. */
    @Transactional
    public long purgeExpiredSessions() {
        return AuthSession.delete("expiresAt < ?1", Instant.now());
    }

    public List<AuthSession> activeSessions() {
        return AuthSession.list("expiresAt > ?1 order by createdAt desc", Instant.now());
    }
}
