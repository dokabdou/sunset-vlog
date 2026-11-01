package app.vlog.controller;

import app.vlog.dto.ApiDtos.ExportResultDto;
import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.ApiDtos.StatsDto;
import app.vlog.entity.AuthSession;
import app.vlog.service.ArchiveService;
import app.vlog.service.AuthService;
import app.vlog.service.MaintenanceService;
import app.vlog.service.StorageService;
import app.vlog.service.StatsService;
import app.vlog.service.VideoService;
import app.vlog.web.ApiException;
import app.vlog.web.AuthFilter;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Bulk operations and dashboard metrics for the admin area. */
@Path("/admin")
@Produces(MediaType.APPLICATION_JSON)
public class AdminController {

    @Inject
    StatsService stats;

    @Inject
    ArchiveService archive;

    @Inject
    VideoService videos;

    @Inject
    MaintenanceService maintenance;

    @Inject
    AuthService auth;

    @Inject
    StorageService storage;

    @GET
    @Path("/stats")
    public StatsDto stats() {
        return stats.dashboard();
    }

    /** Builds the zip archive and returns a short-lived download URL. */
    @POST
    @Path("/export")
    public ExportResultDto export() {
        try {
            return archive.exportAll();
        } catch (IOException e) {
            throw new ApiException(500, "Export failed: " + e.getMessage());
        }
    }

    /** Restores a previously exported archive (or a plain zip of videos). */
    @POST
    @Path("/import/archive")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public ImportResultDto importArchive(@RestForm("file") FileUpload file) {
        if (file == null) {
            throw ApiException.badRequest("No archive uploaded");
        }
        String name = file.fileName() == null ? "archive.zip" : file.fileName();
        if (!name.toLowerCase().endsWith(".zip")) {
            throw ApiException.badRequest("Only .zip archives are supported");
        }
        if (file.size() > storage.exportLimit()) {
            throw ApiException.tooLarge("Archive is larger than the configured import limit");
        }
        try {
            return archive.importUploadedArchive(file.uploadedFile());
        } catch (IOException e) {
            throw new ApiException(500, "Import failed: " + e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(file.uploadedFile());
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    /** Rebuilds thumbnails and duration/width/height metadata for all videos. */
    @POST
    @Path("/reindex")
    public VideoService.ReindexResult reindex() {
        return videos.reindexAll();
    }

    /** Removes expired sessions, orphan tags and stale temporary files. */
    @POST
    @Path("/maintenance")
    public Map<String, Object> maintenance() {
        return maintenance.run();
    }

    /** Permanently deletes everything in the trash. */
    @POST
    @Path("/trash/empty")
    public Map<String, Object> emptyTrash() {
        long count = app.vlog.entity.Video.count("deletedAt is not null");
        videos.emptyTrash();
        return Map.of("purged", count, "at", Instant.now());
    }

    @GET
    @Path("/sessions")
    public List<SessionInfo> sessions(@Context ContainerRequestContext context) {
        AuthSession current = (AuthSession) context.getProperty(AuthFilter.SESSION_PROPERTY);
        return auth.activeSessions().stream()
                .map(s -> new SessionInfo(s.id, s.createdAt, s.expiresAt, s.lastSeenAt,
                        s.userAgent == null ? "unknown" : s.userAgent,
                        current != null && current.id != null && current.id.equals(s.id)))
                .toList();
    }

    public record SessionInfo(Long id, Instant createdAt, Instant expiresAt, Instant lastSeenAt,
                              String userAgent, boolean current) {
    }
}
