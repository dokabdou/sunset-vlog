package app.vlog.controller;

import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.ApiDtos.PageDto;
import app.vlog.dto.AuthDtos.ResumeEntry;
import app.vlog.dto.AuthDtos.SaveProgressRequest;
import app.vlog.dto.AuthDtos.VideoUpdateRequest;
import app.vlog.dto.VideoDto;
import app.vlog.entity.WatchProgress;
import app.vlog.service.StorageService;
import app.vlog.service.VideoImportService;
import app.vlog.service.VideoService;
import app.vlog.web.ApiException;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Path("/videos")
@Produces(MediaType.APPLICATION_JSON)
public class VideoController {

    @Inject
    VideoService videos;

    @Inject
    VideoImportService importer;

    @Inject
    StorageService storage;

    @GET
    public PageDto<VideoDto> list(
            @QueryParam("q") String q,
            @QueryParam("folderId") Long folderId,
            @QueryParam("tag") String tag,
            @QueryParam("favorite") Boolean favorite,
            @QueryParam("sort") @DefaultValue("recent") String sort,
            @QueryParam("page") @DefaultValue("0") int page,
            @QueryParam("size") @DefaultValue("60") int size) {
        return videos.list(new VideoService.VideoFilter(q, folderId, tag, favorite, false, sort, page, size));
    }

    @GET
    @Path("/trash")
    public List<VideoDto> trash() {
        return videos.trash();
    }

    @GET
    @Path("/resume")
    public List<ResumeEntry> resume(@QueryParam("limit") @DefaultValue("12") int limit) {
        return videos.resumeList(limit);
    }

    @GET
    @Path("/{id}")
    public VideoDto get(@PathParam("id") long id) {
        return videos.get(id);
    }

    @PATCH
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    public VideoDto update(@PathParam("id") long id, VideoUpdateRequest request) {
        return videos.update(id, request);
    }

    @POST
    @Path("/{id}/favorite")
    public VideoDto toggleFavorite(@PathParam("id") long id) {
        return videos.toggleFavorite(id);
    }

    @DELETE
    @Path("/{id}")
    public Response delete(@PathParam("id") long id,
                           @QueryParam("permanent") @DefaultValue("false") boolean permanent) {
        if (permanent) {
            videos.purge(id);
        } else {
            videos.softDelete(id);
        }
        return Response.noContent().build();
    }

    @POST
    @Path("/{id}/restore")
    public VideoDto restore(@PathParam("id") long id) {
        videos.restore(id);
        return videos.get(id);
    }

    @POST
    @Path("/{id}/view")
    public Response view(@PathParam("id") long id) {
        videos.recordView(id);
        return Response.noContent().build();
    }

    @PUT
    @Path("/{id}/progress")
    @Consumes(MediaType.APPLICATION_JSON)
    public ProgressResponse saveProgress(@PathParam("id") long id, SaveProgressRequest request) {
        if (request == null) {
            throw ApiException.badRequest("Progress payload is required");
        }
        WatchProgress progress = videos.saveProgress(id, request.positionMs(), request.durationMs());
        return new ProgressResponse(progress.positionMs, progress.durationMs, progress.completed);
    }

    @DELETE
    @Path("/{id}/progress")
    public Response clearProgress(@PathParam("id") long id) {
        videos.clearProgress(id);
        return Response.noContent().build();
    }

    /**
     * Upload endpoint used by the import page and the admin bulk importer.
     * Accepts one or many video files plus shared tags / folder / title.
     */
    @POST
    @Path("/import")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public ImportResultDto importVideos(
            @RestForm("files") List<FileUpload> files,
            @RestForm("title") String title,
            @RestForm("tags") String tags,
            @RestForm("folderId") String folderIdRaw) {
        if (files == null || files.isEmpty()) {
            throw ApiException.badRequest("No video files were uploaded");
        }
        if (files.size() > 100) {
            throw ApiException.badRequest("Please import at most 100 files per batch");
        }
        Long folderId = parseFolderId(folderIdRaw);
        List<String> tagList = splitTags(tags);
        VideoImportService.Batch batch = new VideoImportService.Batch();
        boolean single = files.size() == 1;
        for (FileUpload upload : files) {
            String fileName = upload.fileName() == null ? "upload" : upload.fileName();
            try {
                StorageService.StoredFile stored = storage.store(upload);
                String effectiveTitle = single && title != null && !title.isBlank() ? title.trim() : null;
                batch.add(importer.importStored(stored, effectiveTitle, folderId, tagList, Instant.now(), false, 0));
            } catch (StorageService.UnsupportedMediaException e) {
                batch.error(e.getMessage());
            } catch (Exception e) {
                batch.error(fileName + ": " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }
        return batch.toDto();
    }

    public record ProgressResponse(long positionMs, long durationMs, boolean completed) {
    }

    static Long parseFolderId(String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw)) {
            return null;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value <= 0 ? null : value;
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("folderId must be a number");
        }
    }

    static List<String> splitTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : raw.split("[,;\\n]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }
}
