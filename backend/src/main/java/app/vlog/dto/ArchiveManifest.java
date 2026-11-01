package app.vlog.dto;

import java.time.Instant;
import java.util.List;

/**
 * Portable snapshot used by the admin "export / import" feature.
 * One JSON file plus a media folder, zipped together.
 */
public record ArchiveManifest(
        int version,
        String app,
        Instant exportedAt,
        List<FolderEntry> folders,
        List<VideoEntry> videos) {

    public static final int CURRENT_VERSION = 1;
    public static final String APP_NAME = "sunset-vlog";

    public record FolderEntry(String name, String description, String color) {
    }

    public record VideoEntry(
            String title,
            String description,
            String folder,
            List<String> tags,
            String archivePath,
            String thumbnailPath,
            String originalName,
            String mimeType,
            long sizeBytes,
            long durationMs,
            int width,
            int height,
            boolean favorite,
            long viewCount,
            String contentHash,
            Instant createdAt,
            long resumePositionMs,
            boolean completed) {
    }
}
