package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/** A folder ("trip", "series", ...) used to group vlogs. */
@Entity
@Table(name = "folders",
        uniqueConstraints = @UniqueConstraint(name = "uk_folder_name", columnNames = "name"),
        indexes = @Index(name = "idx_folder_name", columnList = "name"))
public class Folder extends PanacheEntity {

    @Column(nullable = false, length = 120)
    public String name;

    @Column(length = 1000)
    public String description;

    /** Accent colour used in the UI, e.g. {@code #ff7a29}. */
    @Column(length = 20)
    public String color = "#ff7a29";

    @Column(nullable = false)
    public Instant createdAt = Instant.now();

    /**
     * When set, the folder is publicly readable at {@code /s/<token>}: its
     * videos can be listed and streamed without a session. {@code null} means
     * the folder is private.
     */
    @Column(unique = true, length = 64)
    public String shareToken;

    public Instant sharedAt;

    public static Folder findByName(String name) {
        return find("lower(name) = ?1", name == null ? "" : name.trim().toLowerCase()).firstResult();
    }

    public static java.util.List<Folder> listOrdered() {
        return list("order by lower(name)");
    }
}
