package app.vlog.dto;

import app.vlog.dto.ApiDtos.PageDto;

import java.time.Instant;
import java.util.List;

/** Read-only payloads served to visitors of a shared folder (no account). */
public final class PublicDtos {

    private PublicDtos() {
    }

    /**
     * A video as seen by a guest. The media URLs already contain the folder's
     * share token, so no session token is needed by {@code <video>} or
     * {@code <img>} tags.
     */
    public record PublicVideoDto(
            Long id,
            String title,
            String description,
            List<String> tags,
            long durationMs,
            int width,
            int height,
            long viewCount,
            Instant createdAt,
            String streamUrl,
            String thumbnailUrl) {
    }

    /** Folder header plus the first page of its videos. */
    public record SharedFolderDto(
            String name,
            String description,
            String color,
            long videoCount,
            long totalDurationMs,
            Instant createdAt,
            PageDto<PublicVideoDto> videos) {
    }
}
