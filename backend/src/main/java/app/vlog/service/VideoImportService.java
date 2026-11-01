package app.vlog.service;

import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.VideoDto;
import app.vlog.entity.Folder;
import app.vlog.entity.Tag;
import app.vlog.entity.Video;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Persists a freshly uploaded / extracted video file, including metadata
 * extraction and thumbnail generation.
 */
@ApplicationScoped
public class VideoImportService {

    @Inject
    StorageService storage;

    @Inject
    VideoService videos;

    public record Imported(boolean duplicate, VideoDto video, String message) {
    }

    /**
     * Imports a file that already lives in the media directory (as produced by
     * {@link StorageService#store}).
     */
    @Transactional
    public Imported importStored(StorageService.StoredFile stored, String title, Long folderId,
                                 List<String> tagNames, Instant createdAt, boolean favorite,
                                 long viewCount) {
        Video existing = stored.sha256() == null ? null
                : Video.find("contentHash = ?1 and deletedAt is null", stored.sha256()).firstResult();
        if (existing != null) {
            deleteQuietly(stored.path());
            return new Imported(true, null,
                    "Skipped '" + stored.originalName() + "': already imported as '" + existing.title + "'");
        }

        StorageService.MediaInfo info = storage.probe(stored.path());
        String thumbnail = storage.createThumbnail(stored.path(), info.durationMs());

        Video video = new Video();
        video.title = title == null || title.isBlank() ? deriveTitle(stored.originalName()) : title.trim();
        if (video.title.length() > 300) {
            video.title = video.title.substring(0, 300);
        }
        video.storageName = stored.storageName();
        video.thumbnailName = thumbnail;
        video.originalName = stored.originalName();
        video.mimeType = stored.mimeType();
        video.sizeBytes = stored.sizeBytes();
        video.contentHash = stored.sha256();
        video.durationMs = info.durationMs();
        video.width = info.width();
        video.height = info.height();
        video.favorite = favorite;
        video.viewCount = Math.max(0, viewCount);
        video.createdAt = createdAt == null ? Instant.now() : createdAt;
        video.updatedAt = Instant.now();
        if (folderId != null) {
            Folder folder = Folder.findById(folderId);
            if (folder == null) {
                throw app.vlog.web.ApiException.notFound("Folder " + folderId + " not found");
            }
            video.folder = folder;
        }
        if (tagNames != null) {
            Set<Tag> tags = new LinkedHashSet<>();
            for (String raw : tagNames) {
                Tag tag = Tag.findOrCreate(raw);
                if (tag != null) {
                    tags.add(tag);
                }
            }
            video.tags = tags;
        }
        video.persist();
        return new Imported(false, videos.map(video), null);
    }

    /** Copies an arbitrary file into media storage and imports it. */
    public Imported importExternal(Path source, String originalName, String mimeType, String title,
                                   Long folderId, List<String> tagNames, Instant createdAt,
                                   boolean favorite, long viewCount, String knownHash) throws IOException {
        String extension = StorageService.extensionOf(originalName);
        if (!isVideoExtension(extension)) {
            throw new StorageService.UnsupportedMediaException(
                    "Unsupported video format for '" + originalName + "'");
        }
        String storageName = StorageService.newId() + "." + extension;
        Path target = StorageService.safeResolve(storage.videoDir(), storageName);
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        String hash = knownHash;
        if (hash == null || hash.isBlank()) {
            hash = hashOf(target);
        }
        StorageService.StoredFile stored = new StorageService.StoredFile(storageName, originalName,
                mimeType == null ? StorageService.mimeTypeFor(extension) : mimeType,
                Files.size(target), hash, target);
        try {
            return importStored(stored, title, folderId, tagNames, createdAt, favorite, viewCount);
        } catch (RuntimeException e) {
            deleteQuietly(target);
            throw e;
        }
    }

    public static boolean isVideoExtension(String extension) {
        return switch (extension == null ? "" : extension.toLowerCase(Locale.ROOT)) {
            case "mp4", "m4v", "mov", "webm", "mkv", "avi", "ogv", "mpg", "mpeg", "wmv", "flv", "3gp" -> true;
            default -> false;
        };
    }

    public static String deriveTitle(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "Untitled vlog";
        }
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        base = base.replaceAll("[_]+", " ").replaceAll("\\s{2,}", " ").trim();
        return base.isEmpty() ? "Untitled vlog" : base;
    }

    private String hashOf(Path file) throws IOException {
        var digest = StorageService.sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }

    /** Small helper used by the controller layer to accumulate per-file results. */
    public static final class Batch {
        private final List<VideoDto> imported = new ArrayList<>();
        private final List<String> errors = new ArrayList<>();
        private int duplicates;

        public void add(Imported result) {
            if (result.duplicate()) {
                duplicates++;
                errors.add(result.message());
            } else {
                imported.add(result.video());
            }
        }

        public void error(String message) {
            errors.add(message);
        }

        public ImportResultDto toDto() {
            return new ImportResultDto(imported.size(), duplicates, errors.size() - duplicates,
                    List.copyOf(imported), List.copyOf(errors));
        }
    }
}
