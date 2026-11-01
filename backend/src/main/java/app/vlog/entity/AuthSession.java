package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * An authenticated session. Only the SHA-256 hash of the bearer token is
 * persisted, so a database leak cannot be replayed as a valid session.
 */
@Entity
@Table(name = "auth_sessions", indexes = {
        @Index(name = "idx_session_hash", columnList = "tokenHash"),
        @Index(name = "idx_session_expires", columnList = "expiresAt")
})
public class AuthSession extends PanacheEntity {

    @Column(nullable = false, unique = true, length = 64)
    public String tokenHash;

    @Column(nullable = false)
    public Instant createdAt = Instant.now();

    @Column(nullable = false)
    public Instant expiresAt;

    public Instant lastSeenAt = Instant.now();

    public String userAgent;

    public boolean isExpired() {
        return expiresAt.isBefore(Instant.now());
    }
}
