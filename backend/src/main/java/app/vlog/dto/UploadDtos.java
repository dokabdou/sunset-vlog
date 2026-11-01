package app.vlog.dto;

import java.time.Instant;
import java.util.List;

/** Payloads for the resumable, chunked upload used by the import page. */
public final class UploadDtos {

    private UploadDtos() {
    }

    /** Registers a new upload slot before any bytes are sent. */
    public record StartUploadRequest(String fileName, long sizeBytes, String mimeType) {
    }

    /** Current server-side state of one upload session. */
    public record UploadStatusDto(
            String uploadId,
            String fileName,
            long sizeBytes,
            long receivedBytes,
            int chunkSize,
            boolean complete,
            Instant createdAt) {
    }

    /** Metadata applied when the last chunk has arrived. */
    public record CompleteUploadRequest(String title, List<String> tags, Long folderId) {
    }
}
