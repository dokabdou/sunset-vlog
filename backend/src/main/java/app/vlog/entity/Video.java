package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/** A single vlog entry and all metadata needed to play it. */
@Entity
@Table(name = "videos", indexes = {
        @Index(name = "idx_video_deleted", columnList = "deletedAt"),
        @Index(name = "idx_video_created", columnList = "createdAt"),
        @Index(name = "idx_video_hash", columnList = "contentHash")
})
public class Video extends PanacheEntity {

    @Column(nullable = false, length = 300)
    public String title;

    @Column(length = 5000)
    public String description;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "folder_id")
    public Folder folder;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "video_tags",
            joinColumns = @JoinColumn(name = "video_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id"))
    public Set<Tag> tags = new LinkedHashSet<>();

    /** Generated file name inside the media directory. */
    @Column(nullable = false, unique = true, length = 120)
    public String storageName;

    /** Generated thumbnail file name inside the thumbnail directory. */
    @Column(length = 120)
    public String thumbnailName;

    @Column(length = 400)
    public String originalName;

    @Column(length = 120)
    public String mimeType;

    public long sizeBytes;

    public long durationMs;

    public int width;

    public int height;

    public long viewCount;

    public boolean favorite;

    /** SHA-256 of the media payload, used to detect duplicate imports. */
    @Column(length = 64)
    public String contentHash;

    @Column(length = 2000)
    public String processingError;

    @Column(nullable = false)
    public Instant createdAt = Instant.now();

    @Column(nullable = false)
    public Instant updatedAt = Instant.now();

    /** Soft-delete marker; non-null means the video sits in the trash. */
    public Instant deletedAt;

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public static long countActive() {
        return count("deletedAt is null");
    }
}
