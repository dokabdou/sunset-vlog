package app.vlog.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

import java.time.Instant;

/** Last playback position for a video so the user can resume watching. */
@Entity
@Table(name = "watch_progress", indexes = @Index(name = "idx_progress_video", columnList = "video_id"))
public class WatchProgress extends PanacheEntity {

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "video_id", nullable = false, unique = true)
    public Video video;

    @Column(nullable = false)
    public long positionMs;

    @Column(nullable = false)
    public long durationMs;

    @Column(nullable = false)
    public boolean completed;

    @Column(nullable = false)
    public Instant updatedAt = Instant.now();

    public static WatchProgress forVideo(long videoId) {
        return find("video.id", videoId).firstResult();
    }
}
