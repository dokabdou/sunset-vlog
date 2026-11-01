package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * The single administrator account. The password is stored only as a
 * BCrypt hash (cost 12) - never in clear text.
 */
@Entity
@Table(name = "admin_credentials")
public class AdminCredential extends PanacheEntity {

    @Column(nullable = false, unique = true, length = 120)
    public String username;

    /** BCrypt hash ($2a$12$...). */
    @Column(nullable = false, length = 120)
    public String passwordHash;

    /** True while the account still uses the bootstrap password. */
    public boolean mustChangePassword;

    public int failedAttempts;

    public Instant lockedUntil;

    @Column(nullable = false)
    public Instant createdAt = Instant.now();

    @Column(nullable = false)
    public Instant updatedAt = Instant.now();

    public static AdminCredential single() {
        return find("order by id").firstResult();
    }
}
