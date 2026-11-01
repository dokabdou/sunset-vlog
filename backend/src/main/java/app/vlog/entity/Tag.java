package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** A searchable tag. Names are stored normalised (trimmed, lower-case). */
@Entity
@Table(name = "tags",
        uniqueConstraints = @UniqueConstraint(name = "uk_tag_name", columnNames = "name"),
        indexes = @Index(name = "idx_tag_name", columnList = "name"))
public class Tag extends PanacheEntity {

    @Column(nullable = false, length = 64)
    public String name;

    public static String normalise(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("^#+", "")
                .replaceAll("\\s+", "-");
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    public static Tag findOrCreate(String raw) {
        String name = normalise(raw);
        if (name == null) {
            return null;
        }
        Tag tag = find("name", name).firstResult();
        if (tag == null) {
            tag = new Tag();
            tag.name = name;
            tag.persist();
        }
        return tag;
    }
}
