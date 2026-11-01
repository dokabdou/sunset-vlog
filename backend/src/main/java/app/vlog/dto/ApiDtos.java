package app.vlog.dto;

import java.time.Instant;
import java.util.List;

public final class ApiDtos {

    private ApiDtos() {
    }

    /** Tag with the number of active videos carrying it. */
    public record TagDto(String name, long count) {
    }

    /** Generic page envelope. */
    public record PageDto<T>(List<T> items, long total, int page, int size, int totalPages, boolean hasMore) {
        public static <T> PageDto<T> of(List<T> items, long total, int page, int size) {
            int pages = size <= 0 ? 0 : (int) Math.ceil((double) total / size);
            return new PageDto<>(items, total, page, size, pages, (long) (page + 1) * size < total);
        }
    }

    public record FolderStat(Long id, String name, String color, long videoCount, long totalDurationMs) {
    }

    /** Dashboard payload for the admin area. */
    public record StatsDto(
            long videos,
            long folders,
            long tags,
            long favorites,
            long trashed,
            long inProgress,
            long totalDurationMs,
            long averageDurationMs,
            long totalSizeBytes,
            long totalViews,
            List<TagDto> topTags,
            List<FolderStat> folderStats,
            List<VideoDto> recent,
            java.time.Instant generatedAt) {
    }

    /** Result of an upload / bulk import run. */
    public record ImportResultDto(int imported, int duplicates, int failed, List<VideoDto> videos, List<String> errors) {
    }

    /** Prepared archive, ready for download. */
    public record ExportResultDto(String fileName, String downloadUrl, long sizeBytes, int videoCount,
                                  int folderCount, Instant createdAt) {
        public ExportResultDto withDownloadUrl(String url) {
            return new ExportResultDto(fileName, url, sizeBytes, videoCount, folderCount, createdAt);
        }
    }

    public record ImportProgress(int current, int total, String fileName) {
    }
}
