package app.vlog.dto;

import java.time.Instant;

/** Folder summary with aggregates for the folder grid. */
public record FolderDto(
        Long id,
        String name,
        String description,
        String color,
        long videoCount,
        long totalDurationMs,
        Long coverVideoId,
        Instant createdAt,
        String shareToken) {
}
