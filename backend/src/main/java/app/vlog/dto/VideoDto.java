package app.vlog.dto;

import java.time.Instant;
import java.util.List;

/**
 * Everything the UI needs to render one video card / player entry.
 * {@code streamUrl} and {@code thumbnailUrl} are relative to the API root.
 */
public record VideoDto(
        Long id,
        String title,
        String description,
        Long folderId,
        String folderName,
        String folderColor,
        List<String> tags,
        long durationMs,
        int width,
        int height,
        long sizeBytes,
        String mimeType,
        String originalName,
        long viewCount,
        boolean favorite,
        boolean deleted,
        String contentHash,
        long resumePositionMs,
        boolean completed,
        Instant createdAt,
        Instant updatedAt,
        String streamUrl,
        String thumbnailUrl) {
}
