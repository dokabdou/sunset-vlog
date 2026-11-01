package app.vlog.web;

import app.vlog.entity.AuthSession;
import app.vlog.service.MediaService;
import app.vlog.service.StorageService;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Raw Vert.x routes for media streaming (Range support) and static SPA
 * fallback. Kept outside JAX-RS so byte-range handling stays explicit.
 */
@ApplicationScoped
public class MediaRoutes {

    private static final Logger LOG = Logger.getLogger(MediaRoutes.class);
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,160}");
    private static final String INDEX_RESOURCE = "META-INF/resources/index.html";

    @Inject
    MediaService media;

    @Inject
    StorageService storage;

    private volatile byte[] indexHtml;

    void init(@Observes Router router) {
        router.get("/media/:id/stream").blockingHandler(this::stream);
        router.get("/media/:id/thumbnail").blockingHandler(this::thumbnail);
        router.get("/media/:id/download").blockingHandler(this::download);
        // Guest access: the URL carries the folder's share token.
        router.get("/media/share/:token/:id/stream").blockingHandler(this::sharedStream);
        router.get("/media/share/:token/:id/thumbnail").blockingHandler(this::sharedThumbnail);
        router.get("/media/exports/:name").blockingHandler(this::exportFile);
        router.errorHandler(404, this::serveSpa);
    }

    // ------------------------------------------------------------------
    // Auth
    // ------------------------------------------------------------------

    private boolean authorised(RoutingContext ctx) {
        String token = AuthFilter.tokenFromRequest(ctx.request());
        AuthSession session = media.validateToken(token);
        if (session == null) {
            ctx.response().setStatusCode(401)
                    .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                    .end("{\"error\":\"unauthorized\",\"message\":\"Login required\",\"status\":401}");
            return false;
        }
        return true;
    }

    /**
     * Guest media: the path token must be the share token of the folder the
     * video belongs to. Invalid tokens answer 404 (not 401/403) so the route
     * does not reveal whether a video id exists.
     */
    private boolean sharedAuthorised(RoutingContext ctx) {
        Long id = idOf(ctx);
        String token = ctx.pathParam("token");
        if (id == null || token == null || !media.shareAllows(token, id)) {
            error(ctx, 404, "Not found");
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Video stream with byte ranges
    // ------------------------------------------------------------------

    private void stream(RoutingContext ctx) {
        if (!authorised(ctx)) {
            return;
        }
        sendStream(ctx, false);
    }

    private void sharedStream(RoutingContext ctx) {
        if (!sharedAuthorised(ctx)) {
            return;
        }
        sendStream(ctx, true);
    }

    private void sendStream(RoutingContext ctx, boolean shared) {
        Long id = idOf(ctx);
        if (id == null) {
            error(ctx, 400, "Invalid video id");
            return;
        }
        MediaService.MediaRef ref = media.describe(id);
        if (ref == null) {
            error(ctx, 404, "Video not found");
            return;
        }
        Path file;
        try {
            file = storage.videoPath(ref.storageName());
        } catch (IllegalArgumentException e) {
            error(ctx, 404, "Video file not found");
            return;
        }
        if (!Files.isRegularFile(file)) {
            error(ctx, 404, "Video file is missing on disk");
            return;
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            error(ctx, 500, "Cannot read video file");
            return;
        }
        String mime = ref.mimeType() == null ? "video/mp4" : ref.mimeType();
        var response = ctx.response();
        response.putHeader("Accept-Ranges", "bytes")
                .putHeader(HttpHeaders.CONTENT_TYPE, mime)
                // Guest media must revalidate so revoking the share token takes
                // effect instead of a cached range being replayed.
                .putHeader("Cache-Control", shared ? "private, no-cache" : "private, max-age=3600")
                .putHeader("X-Content-Type-Options", "nosniff");

        String rangeHeader = ctx.request().getHeader("Range");
        ByteRange range = ByteRange.parse(rangeHeader, size);
        if (range == null) {
            response.putHeader("Content-Length", String.valueOf(size));
            response.sendFile(file.toAbsolutePath().toString());
            return;
        }
        if (!range.satisfiable()) {
            response.setStatusCode(416)
                    .putHeader("Content-Range", "bytes */" + size)
                    .end();
            return;
        }
        long length = range.end() - range.start() + 1;
        response.setStatusCode(206)
                .putHeader("Content-Range", "bytes " + range.start() + "-" + range.end() + "/" + size)
                .putHeader("Content-Length", String.valueOf(length));
        response.sendFile(file.toAbsolutePath().toString(), range.start(), length);
    }

    private void thumbnail(RoutingContext ctx) {
        if (!authorised(ctx)) {
            return;
        }
        sendThumbnail(ctx, false);
    }

    private void sharedThumbnail(RoutingContext ctx) {
        if (!sharedAuthorised(ctx)) {
            return;
        }
        sendThumbnail(ctx, true);
    }

    private void sendThumbnail(RoutingContext ctx, boolean shared) {
        Long id = idOf(ctx);
        if (id == null) {
            error(ctx, 400, "Invalid video id");
            return;
        }
        MediaService.MediaRef ref = media.describe(id);
        if (ref == null || ref.thumbnailName() == null) {
            error(ctx, 404, "No thumbnail");
            return;
        }
        Path file;
        try {
            file = StorageService.safeResolve(storage.thumbDir(), ref.thumbnailName());
        } catch (IllegalArgumentException e) {
            error(ctx, 404, "No thumbnail");
            return;
        }
        if (!Files.isRegularFile(file)) {
            error(ctx, 404, "No thumbnail");
            return;
        }
        ctx.response()
                .putHeader(HttpHeaders.CONTENT_TYPE, "image/jpeg")
                .putHeader("Cache-Control", shared ? "private, no-cache" : "private, max-age=604800")
                .sendFile(file.toAbsolutePath().toString());
    }

    private void download(RoutingContext ctx) {
        if (!authorised(ctx)) {
            return;
        }
        Long id = idOf(ctx);
        if (id == null) {
            error(ctx, 400, "Invalid video id");
            return;
        }
        MediaService.MediaRef ref = media.describe(id);
        if (ref == null) {
            error(ctx, 404, "Video not found");
            return;
        }
        Path file;
        try {
            file = storage.videoPath(ref.storageName());
        } catch (IllegalArgumentException e) {
            error(ctx, 404, "Video file not found");
            return;
        }
        if (!Files.isRegularFile(file)) {
            error(ctx, 404, "Video file is missing on disk");
            return;
        }
        String name = ref.originalName() == null ? ref.storageName() : ref.originalName();
        responseWithAttachment(ctx, file, name, ref.mimeType());
    }

    private void exportFile(RoutingContext ctx) {
        if (!authorised(ctx)) {
            return;
        }
        String name = ctx.pathParam("name");
        if (name == null || !SAFE_NAME.matcher(name).matches()) {
            error(ctx, 400, "Invalid archive name");
            return;
        }
        Path file = StorageService.safeResolve(storage.exportDir(), name);
        if (!Files.isRegularFile(file)) {
            error(ctx, 404, "Archive not found. Export again.");
            return;
        }
        responseWithAttachment(ctx, file, name, "application/zip");
    }

    private void responseWithAttachment(RoutingContext ctx, Path file, String fileName, String mimeType) {
        String fallback = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        ctx.response()
                .putHeader(HttpHeaders.CONTENT_TYPE, mimeType == null ? "application/octet-stream" : mimeType)
                .putHeader("Content-Disposition", "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded)
                .putHeader("Accept-Ranges", "bytes")
                .sendFile(file.toAbsolutePath().toString());
    }

    // ------------------------------------------------------------------
    // SPA fallback
    // ------------------------------------------------------------------

    private void serveSpa(RoutingContext ctx) {
        String path = ctx.normalizedPath();
        if (path.startsWith("/api") || path.startsWith("/media") || path.startsWith("/q")) {
            error(ctx, 404, "Not found");
            return;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        if (last.contains(".")) {
            error(ctx, 404, "Not found");
            return;
        }
        byte[] index = index();
        if (index == null) {
            ctx.response().setStatusCode(404)
                    .putHeader(HttpHeaders.CONTENT_TYPE, "text/plain")
                    .end("Not found. Build the Angular app (see README) to serve the UI from this server.");
            return;
        }
        ctx.response().setStatusCode(200)
                .putHeader(HttpHeaders.CONTENT_TYPE, "text/html; charset=utf-8")
                .end(Buffer.buffer(index));
    }

    private byte[] index() {
        byte[] cached = indexHtml;
        if (cached != null) {
            return cached;
        }
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(INDEX_RESOURCE)) {
            if (in == null) {
                return null;
            }
            cached = in.readAllBytes();
            indexHtml = cached;
            return cached;
        } catch (IOException e) {
            LOG.debug("Could not read index.html", e);
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static Long idOf(RoutingContext ctx) {
        try {
            return Long.parseLong(ctx.pathParam("id"));
        } catch (NumberFormatException | NullPointerException e) {
            return null;
        }
    }

    private static void error(RoutingContext ctx, int status, String message) {
        ctx.response().setStatusCode(status)
                .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                .end("{\"error\":\"" + message.replace("\"", "'") + "\",\"status\":" + status + "}");
    }

    /** Parsed HTTP byte range. */
    record ByteRange(long start, long end, boolean satisfiable) {

        static ByteRange parse(String header, long size) {
            if (header == null || !header.startsWith("bytes=") || size <= 0) {
                return null;
            }
            String value = header.substring("bytes=".length()).trim();
            int comma = value.indexOf(',');
            if (comma > 0) {
                value = value.substring(0, comma).trim();
            }
            int dash = value.indexOf('-');
            if (dash < 0) {
                return new ByteRange(0, 0, false);
            }
            String startPart = value.substring(0, dash).trim();
            String endPart = value.substring(dash + 1).trim();
            try {
                if (startPart.isEmpty()) {
                    long suffix = Long.parseLong(endPart);
                    if (suffix <= 0) {
                        return new ByteRange(0, 0, false);
                    }
                    long start = Math.max(0, size - suffix);
                    return new ByteRange(start, size - 1, true);
                }
                long start = Long.parseLong(startPart);
                if (start >= size) {
                    return new ByteRange(0, 0, false);
                }
                long end = endPart.isEmpty() ? size - 1 : Long.parseLong(endPart);
                end = Math.min(end, size - 1);
                if (end < start) {
                    return new ByteRange(0, 0, false);
                }
                return new ByteRange(start, end, true);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}

// Media routes are registered outside JAX-RS to control HTTP Range handling.

