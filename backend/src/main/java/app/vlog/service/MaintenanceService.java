package app.vlog.service;

import jakarta.enterprise.context.ApplicationScoped;import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/** Housekeeping: expired sessions, orphan tags, stale temp files and exports. */
@ApplicationScoped
public class MaintenanceService {

    private static final Logger LOG = Logger.getLogger(MaintenanceService.class);

    @Inject
    AuthService auth;

    @Inject
    StatsService stats;

    @Inject
    StorageService storage;

    @Inject
    UploadService uploads;

    public Map<String, Object> run() {
        long sessions = auth.purgeExpiredSessions();
        long tags = stats.pruneOrphanTags();
        long exports = cleanExports();
        long tmpFiles = cleanTempFiles();
        long staleUploads = uploads.cleanupStale();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("expiredSessions", sessions);
        result.put("orphanTags", tags);
        result.put("oldExports", exports);
        result.put("tempFiles", tmpFiles);
        result.put("staleUploads", staleUploads);
        result.put("ranAt", Instant.now());
        LOG.infof("Maintenance: %d sessions, %d tags, %d exports, %d temp files, %d uploads removed",
                sessions, tags, exports, tmpFiles, staleUploads);
        return result;
    }

    private long cleanExports() {
        Path dir = storage.exportDir();
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - 48 * 3600_000L;
        long removed = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                if (p.toFile().lastModified() < cutoff) {
                    try {
                        Files.deleteIfExists(p);
                        removed++;
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not clean exports", e);
        }
        return removed;
    }

    private long cleanTempFiles() {
        Path dir = storage.tmpDir();
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        // Resumable upload sessions have their own (longer) TTL - see UploadService.
        Path uploadSessions = dir.resolve("upload-sessions");
        long cutoff = System.currentTimeMillis() - 6 * 3600_000L;
        long removed = 0;
        try (Stream<Path> stream = Files.walk(dir)) {
            for (Path p : stream.filter(Files::isRegularFile)
                    .filter(p -> !p.startsWith(uploadSessions))
                    .sorted(Comparator.comparingLong(p -> p.toFile().lastModified()))
                    .toList()) {
                if (p.toFile().lastModified() < cutoff) {
                    try {
                        Files.deleteIfExists(p);
                        removed++;
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not clean temp files", e);
        }
        return removed;
    }
}
