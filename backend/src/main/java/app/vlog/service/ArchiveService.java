package app.vlog.service;

import app.vlog.config.VlogConfig;
import app.vlog.dto.ApiDtos.ExportResultDto;
import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.ArchiveManifest;
import app.vlog.dto.ArchiveManifest.FolderEntry;
import app.vlog.dto.ArchiveManifest.VideoEntry;
import app.vlog.entity.Folder;
import app.vlog.entity.Video;
import app.vlog.entity.WatchProgress;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Zip based backup / restore. The archive contains a manifest with all
 * metadata (folders, tags, watch progress) plus the video and thumbnail files.
 */
@ApplicationScoped
public class ArchiveService {

    private static final Logger LOG = Logger.getLogger(ArchiveService.class);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    @Inject
    StorageService storage;

    @Inject
    VideoImportService importer;

    @Inject
    VideoService videos;

    @Inject
    FolderService folders;

    @Inject
    ObjectMapper mapper;

    @Inject
    VlogConfig config;

    // ------------------------------------------------------------------
    // Export
    // ------------------------------------------------------------------

    public ExportResultDto exportAll() throws IOException {
        ArchiveManifest manifest = QuarkusTransaction.requiringNew().call(this::buildManifest);
        String fileName = "sunset-vlog-export-" + STAMP.format(Instant.now()) + ".zip";
        Path temp = Files.createTempFile(storage.tmpDir(), "export-", ".zip");
        int fileCount = 0;
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
            zip.setLevel(6);
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
            zip.closeEntry();

            for (VideoEntry entry : manifest.videos()) {
                if (entry.archivePath() != null) {
                    Path media = safeArchivePath(entry.archivePath());
                    if (media != null && Files.isRegularFile(media)) {
                        zip.putNextEntry(new ZipEntry(entry.archivePath()));
                        Files.copy(media, zip);
                        zip.closeEntry();
                        fileCount++;
                    }
                }
                if (entry.thumbnailPath() != null) {
                    Path thumb = safeArchivePath(entry.thumbnailPath());
                    if (thumb != null && Files.isRegularFile(thumb)) {
                        zip.putNextEntry(new ZipEntry(entry.thumbnailPath()));
                        Files.copy(thumb, zip);
                        zip.closeEntry();
                    }
                }
            }
        } catch (IOException e) {
            Files.deleteIfExists(temp);
            throw e;
        }
        storage.cleanOldExports(48);
        storage.publishExport(temp, fileName);
        return new ExportResultDto(fileName, "/media/exports/" + fileName, Files.size(storage.exportDir().resolve(fileName)),
                manifest.videos().size(), manifest.folders().size(), Instant.now());
    }

    private ArchiveManifest buildManifest() {
        List<FolderEntry> folderEntries = new ArrayList<>();
        for (Folder folder : Folder.listOrdered()) {
            folderEntries.add(new FolderEntry(folder.name, folder.description, folder.color));
        }
        List<Video> videoList = Video.find("select v from Video v where v.deletedAt is null "
                + "order by v.createdAt asc, v.id asc").list();
        List<VideoEntry> entries = new ArrayList<>();
        for (Video video : videoList) {
            WatchProgress progress = WatchProgress.forVideo(video.id);
            entries.add(new VideoEntry(
                    video.title,
                    video.description,
                    video.folder == null ? null : video.folder.name,
                    VideoService.sortNames(video.tags),
                    "videos/" + video.storageName,
                    video.thumbnailName == null ? null : "thumbs/" + video.thumbnailName,
                    video.originalName,
                    video.mimeType,
                    video.sizeBytes,
                    video.durationMs,
                    video.width,
                    video.height,
                    video.favorite,
                    video.viewCount,
                    video.contentHash,
                    video.createdAt,
                    progress == null ? 0 : progress.positionMs,
                    progress != null && progress.completed));
        }
        return new ArchiveManifest(ArchiveManifest.CURRENT_VERSION, ArchiveManifest.APP_NAME, Instant.now(),
                folderEntries, entries);
    }

    private Path safeArchivePath(String archivePath) {
        if (archivePath.startsWith("videos/")) {
            return StorageService.safeResolve(storage.videoDir(), archivePath.substring("videos/".length()));
        }
        if (archivePath.startsWith("thumbs/")) {
            return StorageService.safeResolve(storage.thumbDir(), archivePath.substring("thumbs/".length()));
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Import
    // ------------------------------------------------------------------

    public ImportResultDto importArchive(Path zipFile) throws IOException {
        Path workDir = Files.createTempDirectory(storage.tmpDir(), "import-");
        try {
            extract(zipFile, workDir);
            ArchiveManifest manifest = readManifest(workDir);
            if (manifest != null) {
                return importFromManifest(manifest, workDir);
            }
            return importLooseFiles(workDir);
        } finally {
            deleteRecursively(workDir);
        }
    }

    private ImportResultDto importFromManifest(ArchiveManifest manifest, Path workDir) {
        VideoImportService.Batch batch = new VideoImportService.Batch();
        if (manifest.version() > ArchiveManifest.CURRENT_VERSION) {
            batch.error("Archive was created by a newer version (v" + manifest.version() + ")");
            return batch.toDto();
        }
        // 1. Folders first so videos can be attached to them.
        if (manifest.folders() != null) {
            for (FolderEntry folder : manifest.folders()) {
                try {
                    folders.ensure(folder.name(), folder.description(), folder.color());
                } catch (RuntimeException e) {
                    batch.error("Folder '" + folder.name() + "': " + e.getMessage());
                }
            }
        }
        // 2. Videos
        if (manifest.videos() != null) {
            for (VideoEntry entry : manifest.videos()) {
                try {
                    importEntry(entry, workDir, batch);
                } catch (Exception e) {
                    LOG.warnf(e, "Could not import %s", entry.archivePath());
                    batch.error("'" + entry.title() + "': " + e.getMessage());
                }
            }
        }
        return batch.toDto();
    }

    private void importEntry(VideoEntry entry, Path workDir, VideoImportService.Batch batch) throws IOException {
        Path media = resolveInside(workDir, entry.archivePath());
        if (media == null || !Files.isRegularFile(media)) {
            batch.error("Missing media file for '" + entry.title() + "'");
            return;
        }
        Long folderId = null;
        if (entry.folder() != null && !entry.folder().isBlank()) {
            Folder folder = folders.ensure(entry.folder(), null, null);
            folderId = folder.id;
        }
        String originalName = entry.originalName() != null ? entry.originalName()
                : Path.of(entry.archivePath()).getFileName().toString();
        VideoImportService.Imported imported = importer.importExternal(media, originalName, entry.mimeType(),
                entry.title(), folderId, entry.tags(), entry.createdAt(), entry.favorite(),
                entry.viewCount(), entry.contentHash());
        if (imported.duplicate()) {
            batch.add(imported);
            return;
        }
        if (entry.resumePositionMs() > 0 && imported.video() != null) {
            videos.saveProgress(imported.video().id(), entry.resumePositionMs(),
                    entry.durationMs() > 0 ? entry.durationMs() : 0);
            if (entry.completed()) {
                // Mark as completed by jumping to the end.
                if (entry.durationMs() > 0) {
                    videos.saveProgress(imported.video().id(), entry.durationMs(), entry.durationMs());
                }
            }
        }
        batch.add(imported);
    }

    /** Archives without manifest: treat every video file as a new vlog. */
    private ImportResultDto importLooseFiles(Path workDir) throws IOException {
        VideoImportService.Batch batch = new VideoImportService.Batch();
        List<Path> videosFound;
        try (var stream = Files.walk(workDir)) {
            videosFound = stream.filter(Files::isRegularFile)
                    .filter(p -> VideoImportService.isVideoExtension(StorageService.extensionOf(p.toString())))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
        for (Path file : videosFound) {
            try {
                Long folderId = null;
                Path parent = file.getParent();
                if (parent != null && !parent.equals(workDir) && parent.getFileName() != null) {
                    folderId = folders.ensure(parent.getFileName().toString(), null, null).id;
                }
                batch.add(importer.importExternal(file, file.getFileName().toString(),
                        StorageService.mimeTypeFor(StorageService.extensionOf(file.toString())),
                        VideoImportService.deriveTitle(file.getFileName().toString()), folderId,
                        List.of(), Instant.now(), false, 0, null));
            } catch (Exception e) {
                batch.error("'" + file.getFileName() + "': " + e.getMessage());
            }
        }
        if (videosFound.isEmpty()) {
            batch.error("No videos and no manifest.json found in the archive");
        }
        return batch.toDto();
    }

    private ArchiveManifest readManifest(Path workDir) throws IOException {
        Path manifestFile = workDir.resolve("manifest.json");
        if (!Files.isRegularFile(manifestFile)) {
            return null;
        }
        return mapper.readValue(Files.readAllBytes(manifestFile), ArchiveManifest.class);
    }

    private void extract(Path zipFile, Path targetDir) throws IOException {
        Set<String> seen = new java.util.HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) {
                    throw new IOException("Refusing unsafe archive entry: " + name);
                }
                if (!seen.add(name)) {
                    continue;
                }
                Path target = targetDir.resolve(name).normalize();
                if (!target.startsWith(targetDir)) {
                    throw new IOException("Refusing unsafe archive entry: " + name);
                }
                Files.createDirectories(target.getParent());
                try (OutputStream out = Files.newOutputStream(target)) {
                    zip.transferTo(out);
                }
            }
        }
    }

    private static Path resolveInside(Path root, String relative) {
        if (relative == null) {
            return null;
        }
        Path resolved = root.resolve(relative.replace('\\', '/')).normalize();
        return resolved.startsWith(root) ? resolved : null;
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }

    /** Copies an uploaded archive to a temp file and imports it. */
    public ImportResultDto importUploadedArchive(Path uploadedFile) throws IOException {
        Path temp = Files.createTempFile(storage.tmpDir(), "archive-", ".zip");
        try {
            Files.copy(uploadedFile, temp, StandardCopyOption.REPLACE_EXISTING);
            return importArchive(temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
