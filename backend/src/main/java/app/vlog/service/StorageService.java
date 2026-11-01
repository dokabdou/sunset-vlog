package app.vlog.service;

import app.vlog.config.VlogConfig;
import app.vlog.entity.Video;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Owns the on-disk media layout: {@code data/videos}, {@code data/thumbs},
 * {@code data/tmp} and {@code data/exports}. Also wraps ffmpeg/ffprobe so the
 * rest of the application never has to think about processes.
 */
@ApplicationScoped
public class StorageService {

    private static final Logger LOG = Logger.getLogger(StorageService.class);
    private static final Set<String> VIDEO_EXTENSIONS = Set.of(
            "mp4", "m4v", "mov", "webm", "mkv", "avi", "ogv", "mpg", "mpeg", "wmv", "flv", "3gp");
    private static final long PROBE_TIMEOUT_SECONDS = 45;

    @Inject
    VlogConfig config;

    @Inject
    ObjectMapper mapper;

    private Path dataDir;
    private Path videoDir;
    private Path thumbDir;
    private Path tmpDir;
    private Path exportDir;
    private volatile Boolean ffmpegAvailable;

    @PostConstruct
    void init() {
        ensureDirectories();
    }

    public void ensureDirectories() {
        try {
            dataDir = Path.of(config.dataDir()).toAbsolutePath().normalize();
            videoDir = dataDir.resolve(config.media().videoDir());
            thumbDir = dataDir.resolve(config.media().thumbDir());
            tmpDir = dataDir.resolve("tmp");
            exportDir = dataDir.resolve("exports");
            Files.createDirectories(videoDir);
            Files.createDirectories(thumbDir);
            Files.createDirectories(tmpDir);
            Files.createDirectories(exportDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create media directories under " + config.dataDir(), e);
        }
    }

    public Path dataDir() {
        return dataDir;
    }

    public Path videoDir() {
        return videoDir;
    }

    public Path thumbDir() {
        return thumbDir;
    }

    public Path exportDir() {
        return exportDir;
    }

    public Path tmpDir() {
        return tmpDir;
    }

    public Path videoPath(Video video) {
        return safeResolve(videoDir, video.storageName);
    }

    public Path videoPath(String storageName) {
        return safeResolve(videoDir, storageName);
    }

    public Path thumbnailPath(Video video) {
        if (video.thumbnailName == null || video.thumbnailName.isBlank()) {
            return null;
        }
        Path p = safeResolve(thumbDir, video.thumbnailName);
        return Files.isRegularFile(p) ? p : null;
    }

    /** Resolves {@code name} below {@code root}, refusing traversal outside it. */
    public static Path safeResolve(Path root, String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Missing file name");
        }
        Path resolved = root.resolve(name).normalize();
        if (!resolved.startsWith(root.normalize())) {
            throw new IllegalArgumentException("Illegal file name: " + name);
        }
        return resolved;
    }

    // ------------------------------------------------------------------
    // Upload handling
    // ------------------------------------------------------------------

    public record StoredFile(String storageName, String originalName, String mimeType,
                             long sizeBytes, String sha256, Path path) {
    }

    /** Copies an uploaded part to permanent storage while hashing it. */
    public StoredFile store(FileUpload upload) throws IOException {
        String originalName = upload.fileName() == null ? "video.mp4" : Path.of(upload.fileName()).getFileName().toString();
        String extension = extensionOf(originalName);
        if (!VIDEO_EXTENSIONS.contains(extension)) {
            throw new UnsupportedMediaException(
                    "Unsupported video format " + (extension.isEmpty() ? "(none)" : "." + extension)
                            + " for " + originalName);
        }
        long size = upload.size();
        if (size > config.importMaxFileSize()) {
            throw new UnsupportedMediaException("File too large: " + originalName);
        }
        String storageName = newId() + "." + extension;
        Path target = safeResolve(videoDir, storageName);
        MessageDigest digest = sha256();
        long written = 0;
        try (InputStream in = Files.newInputStream(upload.uploadedFile());
             OutputStream rawOut = Files.newOutputStream(target);
             DigestOutputStream out = new DigestOutputStream(rawOut, digest)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                written += read;
            }
        } catch (IOException e) {
            Files.deleteIfExists(target);
            throw e;
        }
        String mimeType = upload.contentType() != null && upload.contentType().startsWith("video/")
                ? upload.contentType()
                : mimeTypeFor(extension);
        return new StoredFile(storageName, originalName, mimeType, written,
                HexFormat.of().formatHex(digest.digest()), target);
    }

    public void deleteVideoFile(Video video) {
        try {
            Files.deleteIfExists(videoPath(video));
        } catch (IOException e) {
            LOG.warnf(e, "Could not delete media file for video %d", video.id);
        }
        if (video.thumbnailName != null) {
            deleteThumbnail(video.thumbnailName);
        }
    }

    public void deleteThumbnail(String thumbnailName) {
        if (thumbnailName == null || thumbnailName.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(safeResolve(thumbDir, thumbnailName));
        } catch (IOException | IllegalArgumentException e) {
            LOG.warnf(e, "Could not delete thumbnail %s", thumbnailName);
        }
    }

    public long exportLimit() {
        return config.importMaxFileSize();
    }

    // ------------------------------------------------------------------
    // ffprobe / ffmpeg
    // ------------------------------------------------------------------

    public record MediaInfo(long durationMs, int width, int height) {
        public static final MediaInfo UNKNOWN = new MediaInfo(0, 0, 0);
    }

    public MediaInfo probe(Path file) {
        if (!ffmpegAvailable()) {
            return MediaInfo.UNKNOWN;
        }
        List<String> cmd = List.of(config.ffprobeCommand(), "-v", "error", "-print_format", "json",
                "-show_format", "-show_streams", file.toAbsolutePath().toString());
        ProcessResult result = run(cmd, PROBE_TIMEOUT_SECONDS);
        if (result.exitCode() != 0 || result.stdout().isBlank()) {
            LOG.debugf("ffprobe failed for %s: %s", file, result.stderr());
            return MediaInfo.UNKNOWN;
        }
        try {
            JsonNode root = mapper.readTree(result.stdout());
            double durationSeconds = root.path("format").path("duration").asDouble(0);
            int width = 0;
            int height = 0;
            int rotation = 0;
            for (JsonNode stream : root.path("streams")) {
                if ("video".equals(stream.path("codec_type").asText())) {
                    width = stream.path("width").asInt(0);
                    height = stream.path("height").asInt(0);
                    rotation = stream.path("tags").path("rotate").asInt(0);
                    for (JsonNode sideData : stream.path("side_data_list")) {
                        if (sideData.has("rotation")) {
                            rotation = (int) sideData.path("rotation").asDouble(0);
                        }
                    }
                    break;
                }
            }
            if (Math.abs(rotation) == 90 || Math.abs(rotation) == 270) {
                int swap = width;
                width = height;
                height = swap;
            }
            long durationMs = durationSeconds > 0 ? Math.round(durationSeconds * 1000) : 0;
            return new MediaInfo(durationMs, width, height);
        } catch (Exception e) {
            LOG.debugf(e, "Could not parse ffprobe output for %s", file);
            return MediaInfo.UNKNOWN;
        }
    }

    /**
     * Grabs a single frame as JPEG. Returns the generated thumbnail file name,
     * or {@code null} when ffmpeg is unavailable or failed.
     */
    public String createThumbnail(Path videoFile, long durationMs) {
        if (!ffmpegAvailable()) {
            return null;
        }
        String name = newId() + ".jpg";
        Path output = safeResolve(thumbDir, name);
        double seekSeconds = durationMs > 6000 ? Math.min(4.0, durationMs / 1000.0 * 0.12) : 0.0;
        if (durationMs > 0 && durationMs < 1500) {
            seekSeconds = 0.0;
        }
        String scale = "scale=w=" + config.media().thumbWidth() + ":h=-2:force_original_aspect_ratio=decrease";
        for (double seek : new double[]{seekSeconds, 0.0}) {
            List<String> cmd = List.of(config.ffmpegCommand(), "-hide_banner", "-loglevel", "error", "-y",
                    "-ss", String.format(Locale.ROOT, "%.2f", seek),
                    "-i", videoFile.toAbsolutePath().toString(),
                    "-frames:v", "1",
                    "-vf", scale,
                    "-q:v", String.valueOf(config.media().thumbQuality()),
                    output.toAbsolutePath().toString());
            ProcessResult result = run(cmd, 60);
            if (result.exitCode() == 0 && Files.isRegularFile(output)) {
                try {
                    return Files.size(output) > 0 ? name : null;
                } catch (IOException ignored) {
                    return null;
                }
            }
            LOG.debugf("ffmpeg thumbnail attempt failed at %.2fs: %s", seek, result.stderr());
        }
        try {
            Files.deleteIfExists(output);
        } catch (IOException ignored) {
            // best effort
        }
        return null;
    }

    public boolean ffmpegAvailable() {
        Boolean available = ffmpegAvailable;
        if (available == null) {
            ProcessResult result = run(List.of(config.ffmpegCommand(), "-version"), 15);
            available = result.exitCode() == 0;
            ffmpegAvailable = available;
            if (!available) {
                LOG.warn("ffmpeg is not available - thumbnails and durations will be skipped. "
                        + "Install ffmpeg or set vlog.ffmpeg.command.");
            }
        }
        return available;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    public record ProcessResult(int exitCode, String stdout, String stderr) {
    }

    private ProcessResult run(List<String> command, long timeoutSeconds) {
        Path out = null;
        Path err = null;
        Process process = null;
        try {
            // Redirect to files: no pipes involved, which also keeps the process
            // fully compatible with sandboxed environments.
            out = Files.createTempFile(tmpDir, "proc-out-", ".log");
            err = Files.createTempFile(tmpDir, "proc-err-", ".log");
            ProcessBuilder builder = new ProcessBuilder(command)
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile());
            process = builder.start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new ProcessResult(-1, "", "timeout after " + timeoutSeconds + "s");
            }
            String stdout = Files.readString(out);
            String stderr = Files.readString(err);
            return new ProcessResult(process.exitValue(), stdout, stderr);
        } catch (IOException e) {
            return new ProcessResult(-2, "", e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new ProcessResult(-3, "", "interrupted");
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }

    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String extensionOf(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String mimeTypeFor(String extension) {
        return switch (extension) {
            case "mp4", "m4v" -> "video/mp4";
            case "mov" -> "video/quicktime";
            case "webm" -> "video/webm";
            case "mkv" -> "video/x-matroska";
            case "avi" -> "video/x-msvideo";
            case "ogv" -> "video/ogg";
            case "mpg", "mpeg" -> "video/mpeg";
            case "wmv" -> "video/x-ms-wmv";
            case "flv" -> "video/x-flv";
            case "3gp" -> "video/3gpp";
            default -> "application/octet-stream";
        };
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(byte[] value) {
        return HexFormat.of().formatHex(sha256().digest(value));
    }

    /** Streams a file through SHA-256 without loading it into memory. */
    public static String hashFile(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Moves a temp file into the exports directory, returning its final name. */
    public String publishExport(Path tempFile, String fileName) throws IOException {
        Path target = safeResolve(exportDir, fileName);
        Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
        return fileName;
    }

    public void cleanOldExports(long maxAgeHours) {
        if (!Files.isDirectory(exportDir)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - maxAgeHours * 3600_000L;
        try (var stream = Files.list(exportDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.toFile().lastModified() < cutoff)
                    .forEach(StorageService::deleteQuietly);
        } catch (IOException e) {
            LOG.debug("Could not clean old exports", e);
        }
    }

    /** Thrown when an upload is not an acceptable video file. */
    public static class UnsupportedMediaException extends RuntimeException {
        public UnsupportedMediaException(String message) {
            super(message);
        }
    }
}
