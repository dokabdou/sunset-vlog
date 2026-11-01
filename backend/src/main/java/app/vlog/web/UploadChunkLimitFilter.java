package app.vlog.web;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.config.ConfigProvider;

import java.time.Instant;

/**
 * Rejects an oversized chunk before RESTEasy Reactive buffers it into a
 * {@code byte[]}. The global body limit is 4 GB (needed by the multipart import
 * and archive restore); a chunk of that size would exhaust the heap, so upload
 * chunks get their own much smaller cap.
 *
 * <p>The limit is read lazily instead of being injected: JAX-RS providers are
 * instantiated before the config-mapping bean is available.
 */
@Provider
@Priority(Priorities.USER)
public class UploadChunkLimitFilter implements ContainerRequestFilter {

    private static final long DEFAULT_MAX_CHUNK_MB = 32;

    @Override
    public void filter(ContainerRequestContext context) {
        if (!"PUT".equalsIgnoreCase(context.getMethod())) {
            return;
        }
        String path = context.getUriInfo().getPath();
        if (!path.startsWith("uploads/") || !path.endsWith("/chunks")) {
            return;
        }
        long length = context.getLength();
        if (length <= 0) {
            return;
        }
        long max = maxChunkMb() * 1024L * 1024L;
        if (length > max) {
            context.abortWith(Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(new ApiExceptionMappers.ErrorBody("payload_too_large",
                            "Chunk too large: " + length + " bytes (limit " + max + ")", 413, Instant.now()))
                    .build());
        }
    }

    private static long maxChunkMb() {
        try {
            return ConfigProvider.getConfig()
                    .getOptionalValue("vlog.upload.max-chunk-mb", Integer.class)
                    .orElse((int) DEFAULT_MAX_CHUNK_MB);
        } catch (RuntimeException e) {
            return DEFAULT_MAX_CHUNK_MB;
        }
    }
}
