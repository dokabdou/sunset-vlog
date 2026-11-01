package app.vlog.service;

import app.vlog.config.VlogConfig;
import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.UploadDtos.CompleteUploadRequest;
import app.vlog.dto.UploadDtos.StartUploadRequest;
import app.vlog.dto.UploadDtos.UploadStatusDto;
import app.vlog.entity.Folder;
import app.vlog.web.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Resumable upload sessions.
 *
 * <p>The import page sends a large iPhone clip in small chunks. Each chunk is
 * appended to {@code data/tmp/upload-sessions/<id>/part}; the state survives a
 * dropped connection, a suspended Safari tab, a proxy timeout, or even a
 * backend restart, and a retry only has to resend the chunk that failed.
 *
 * <p>When the last byte arrives the file is moved into the media directory in
 * one rename, hashed, and handed to {@link VideoImportService} - so
 * thumbnails, duplicate detection and folder/tag handling are identical to the
 * classic multipart import.
 */
@ApplicationScoped
public class UploadService {

    private static final Logger LOG = Logger.getLogger(UploadService.class);

    private static final String PART = "part";
    private static final String META = "meta.json";
    private static final String RESULT = "result.json";
    private static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    private static final long MEBIBYTE = 1024L * 1024L;

    @Inject
    StorageService storage;

    @Inject
    VideoImportService importer;

    @Inject
    VlogConfig config;

    @Inject
    ObjectMapper mapper;

    /** One lock per session: chunks of the same file are applied one at a time. */
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    /** Throttles the opportunistic sweep for abandoned sessions. */
    private volatile long lastCleanupAt;

    record UploadMeta(String uploadId, String fileName, String mimeType, long sizeBytes, Instant createdAt) {
    }

    // ------------------------------------------------------------------ start

    public UploadStatusDto start(StartUploadRequest request) {
        maybeCleanup();
        if (request == null) {
            throw ApiException.badRequest("Upload metadata is required");
        }
        String fileName = baseName(request.fileName());
        if (fileName.isBlank()) {
            throw ApiException.badRequest("fileName is required");
        }
        String extension = StorageService.extensionOf(fileName);
        if (!VideoImportService.isVideoExtension(extension)) {
            throw new StorageService.UnsupportedMediaException(
                    "Unsupported video format for '" + fileName + "'");
        }
        long size = request.sizeBytes();
        if (size <= 0) {
            throw ApiException.badRequest("sizeBytes must be greater than zero");
        }
        if (size > config.importMaxFileSize()) {
            throw ApiException.tooLarge("File too large: '" + fileName + "' (limit "
                    + config.importMaxFileSize() + " bytes)");
        }

        String uploadId = StorageService.newId();
        Path dir = sessionDir(uploadId);
        try {
            Files.createDirectories(dir);
            Files.createFile(dir.resolve(PART));
            UploadMeta meta = new UploadMeta(uploadId, fileName, mimeTypeOf(request.mimeType(), extension),
                    size, Instant.now());
            mapper.writeValue(dir.resolve(META).toFile(), meta);
            LOG.infof("Upload %s started: %s (%d bytes)", uploadId, fileName, size);
            return status(meta, 0, false);
        } catch (IOException e) {
            deleteRecursively(dir);
            throw new IllegalStateException("Could not start the upload: " + e.getMessage(), e);
        }
    }

    // ----------------------------------------------------------------- status

    public UploadStatusDto status(String uploadId) {
        Path dir = existingSession(uploadId);
        UploadMeta meta = readMeta(dir);
        boolean completed = Files.exists(dir.resolve(RESULT));
        long received = completed ? meta.sizeBytes() : sizeOf(dir.resolve(PART));
        return status(meta, received, completed);
    }

    // ----------------------------------------------------------------- append

    /**
     * Appends one chunk. The request is idempotent: resending a chunk that is
     * already on disk returns the current offset instead of doubling the data.
     */
    public UploadStatusDto append(String uploadId, Long offset, byte[] data) {
        requireValidId(uploadId);
        if (offset == null || offset < 0) {
            throw ApiException.badRequest("offset is required and must be zero or greater");
        }
        if (data == null || data.length == 0) {
            throw ApiException.badRequest("The chunk body is empty");
        }
        long maxChunk = (long) Math.max(1, config.upload().maxChunkMb()) * MEBIBYTE;
        if (data.length > maxChunk) {
            throw ApiException.tooLarge("Chunk too large: " + data.length + " bytes (limit " + maxChunk + ")");
        }

        synchronized (lockFor(uploadId)) {
            Path dir = existingSession(uploadId);
            UploadMeta meta = readMeta(dir);
            if (Files.exists(dir.resolve(RESULT))) {
                throw ApiException.conflict("Upload already completed");
            }
            Path part = dir.resolve(PART);
            long current = sizeOf(part);
            long end = offset + data.length;
            if (offset > current) {
                throw ApiException.conflict("Chunk offset " + offset
                        + " is ahead of the upload (" + current + " bytes received)");
            }
            if (end > meta.sizeBytes()) {
                throw ApiException.badRequest("Chunk overflows the declared file size ("
                        + meta.sizeBytes() + " bytes)");
            }
            if (end <= current) {
                return status(meta, current, false);
            }
            int skip = (int) (current - offset);
            try (FileChannel channel = FileChannel.open(part,
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(data, skip, data.length - skip);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(false);
            } catch (IOException e) {
                throw new IllegalStateException("Could not store the chunk: " + e.getMessage(), e);
            }
            return status(meta, sizeOf(part), false);
        }
    }

    // --------------------------------------------------------------- complete

    /**
     * Finalises the session: the assembled file becomes a video. Calling this
     * again (e.g. after a lost response) returns the stored result instead of
     * importing a second copy.
     */
    public ImportResultDto complete(String uploadId, CompleteUploadRequest request) {
        requireValidId(uploadId);
        synchronized (lockFor(uploadId)) {
            Path dir = existingSession(uploadId);
            Path resultFile = dir.resolve(RESULT);
            if (Files.exists(resultFile)) {
                return readResult(resultFile);
            }
            UploadMeta meta = readMeta(dir);
            Path part = dir.resolve(PART);
            long size = sizeOf(part);
            if (size < meta.sizeBytes()) {
                throw ApiException.conflict("Upload incomplete: " + size + " of "
                        + meta.sizeBytes() + " bytes received");
            }

            Long folderId = request == null ? null : request.folderId();
            if (folderId != null && Folder.findById(folderId) == null) {
                throw ApiException.notFound("Folder " + folderId + " not found");
            }
            List<String> tags = request == null || request.tags() == null ? List.of() : request.tags();
            String title = request == null ? null : request.title();

            String extension = StorageService.extensionOf(meta.fileName());
            String storageName = StorageService.newId() + "." + extension;
            Path target = StorageService.safeResolve(storage.videoDir(), storageName);
            String hash;
            try {
                hash = StorageService.hashFile(part);
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new IllegalStateException("Could not finalise the upload: " + e.getMessage(), e);
            }

            StorageService.StoredFile stored = new StorageService.StoredFile(storageName,
                    meta.fileName(), meta.mimeType(), size, hash, target);
            try {
                VideoImportService.Imported imported = importer.importStored(stored, title, folderId,
                        tags, Instant.now(), false, 0);
                VideoImportService.Batch batch = new VideoImportService.Batch();
                batch.add(imported);
                ImportResultDto dto = batch.toDto();
                mapper.writeValue(resultFile.toFile(), dto);
                LOG.infof("Upload %s completed: %s (%d bytes)", uploadId, meta.fileName(), size);
                return dto;
            } catch (RuntimeException | IOException e) {
                // Hand the bytes back so the client can retry finalising.
                try {
                    if (Files.exists(target) && !Files.exists(part)) {
                        Files.move(target, part);
                    }
                } catch (IOException ignored) {
                    // best effort
                }
                if (e instanceof IOException io) {
                    throw new IllegalStateException("Could not record the import result: " + io.getMessage(), io);
                }
                throw (RuntimeException) e;
            }
        }
    }

    // ------------------------------------------------------------------ abort

    public void abort(String uploadId) {
        requireValidId(uploadId);
        synchronized (lockFor(uploadId)) {
            deleteRecursively(existingSession(uploadId));
        }
        locks.remove(uploadId);
        LOG.infof("Upload %s aborted", uploadId);
    }

    /** Deletes sessions that were abandoned (or never resumed) for too long. */
    public long cleanupStale() {
        Path root = root();
        if (!Files.isDirectory(root)) {
            return 0;
        }
        long cutoff = System.currentTimeMillis()
                - Duration.ofHours(Math.max(1, config.upload().sessionTtlHours())).toMillis();
        long removed = 0;
        try (Stream<Path> stream = Files.list(root)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                if (lastTouched(dir) < cutoff && deleteRecursively(dir)) {
                    removed++;
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not clean stale uploads", e);
        }
        return removed;
    }

    // ---------------------------------------------------------------- helpers

    /** Sweeps abandoned sessions at most once an hour, without a scheduler. */
    private void maybeCleanup() {
        long now = System.currentTimeMillis();
        if (now - lastCleanupAt < 3_600_000L) {
            return;
        }
        lastCleanupAt = now;
        try {
            long removed = cleanupStale();
            if (removed > 0) {
                LOG.infof("Removed %d abandoned upload session(s)", removed);
            }
        } catch (RuntimeException e) {
            LOG.debugf(e, "Could not clean abandoned uploads");
        }
    }

    public Path root() {
        Path root = storage.tmpDir().resolve("upload-sessions");
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create the upload directory " + root, e);
        }
        return root;
    }

    private UploadStatusDto status(UploadMeta meta, long received, boolean complete) {
        return new UploadStatusDto(meta.uploadId(), meta.fileName(), meta.sizeBytes(), received,
                chunkSizeBytes(), complete, meta.createdAt());
    }

    private int chunkSizeBytes() {
        int mb = Math.max(1, Math.min(config.upload().chunkSizeMb(), config.upload().maxChunkMb()));
        return (int) (mb * MEBIBYTE);
    }

    private Path sessionDir(String uploadId) {
        requireValidId(uploadId);
        return StorageService.safeResolve(root(), uploadId);
    }

    private Path existingSession(String uploadId) {
        Path dir = sessionDir(uploadId);
        if (!Files.isDirectory(dir)) {
            throw ApiException.notFound("Upload session not found or expired");
        }
        return dir;
    }

    private static void requireValidId(String uploadId) {
        if (uploadId == null || !ID.matcher(uploadId).matches()) {
            throw ApiException.notFound("Upload session not found or expired");
        }
    }

    private Object lockFor(String uploadId) {
        return locks.computeIfAbsent(uploadId, key -> new Object());
    }

    private UploadMeta readMeta(Path dir) {
        try {
            return mapper.readValue(dir.resolve(META).toFile(), UploadMeta.class);
        } catch (IOException e) {
            throw ApiException.notFound("Upload session not found or expired");
        }
    }

    private ImportResultDto readResult(Path resultFile) {
        try {
            return mapper.readValue(resultFile.toFile(), ImportResultDto.class);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the stored upload result", e);
        }
    }

    private static long lastTouched(Path dir) {
        long newest = 0;
        for (String name : new String[]{PART, META, RESULT}) {
            Path file = dir.resolve(name);
            try {
                newest = Math.max(newest, Files.getLastModifiedTime(file).toMillis());
            } catch (IOException ignored) {
                // file absent - ignore
            }
        }
        return newest;
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    private static boolean deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return false;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String baseName(String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        return name.trim();
    }

    private static String mimeTypeOf(String provided, String extension) {
        if (provided != null && provided.toLowerCase().startsWith("video/")) {
            return provided;
        }
        return StorageService.mimeTypeFor(extension);
    }
}
