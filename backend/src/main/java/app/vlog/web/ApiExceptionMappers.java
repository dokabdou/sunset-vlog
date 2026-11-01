package app.vlog.web;

import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Turns exceptions into a consistent JSON error envelope. */
@Provider
public class ApiExceptionMappers {

    private static final Logger LOG = Logger.getLogger(ApiExceptionMappers.class);

    public record ErrorBody(String error, String message, int status, Instant timestamp) {
    }

    private Response build(int status, String message) {
        ErrorBody body = new ErrorBody(reasonFor(status), message, status, Instant.now());
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body).build();
    }

    private static String reasonFor(int status) {
        return switch (status) {
            case 400 -> "bad_request";
            case 401 -> "unauthorized";
            case 403 -> "forbidden";
            case 404 -> "not_found";
            case 409 -> "conflict";
            case 413 -> "payload_too_large";
            case 415 -> "unsupported_media_type";
            case 429 -> "too_many_requests";
            default -> "error";
        };
    }

    @ServerExceptionMapper
    public Response handleApiException(ApiException e) {
        return build(e.status(), e.getMessage());
    }

    @ServerExceptionMapper
    public Response handleNotFound(jakarta.ws.rs.NotFoundException e) {
        return build(404, "Not found");
    }

    @ServerExceptionMapper
    public Response handleValidation(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .collect(Collectors.joining(", "));
        return build(400, message.isBlank() ? "Validation failed" : message);
    }

    @ServerExceptionMapper
    public Response handleWebApplication(WebApplicationException e) {
        int status = e.getResponse() == null ? 500 : e.getResponse().getStatus();
        return build(status, e.getMessage() == null ? "Request failed" : e.getMessage());
    }

    @ServerExceptionMapper
    public Response handleIllegalArgument(IllegalArgumentException e) {
        return build(400, e.getMessage() == null ? "Invalid request" : e.getMessage());
    }

    @ServerExceptionMapper
    public Response handleUnsupportedMedia(app.vlog.service.StorageService.UnsupportedMediaException e) {
        return build(415, e.getMessage());
    }

    @ServerExceptionMapper
    public Response handleUnexpected(Throwable e) {
        LOG.error("Unhandled error", e);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "internal_error");
        body.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        body.put("status", 500);
        body.put("timestamp", Instant.now().toString());
        return Response.status(500).type(MediaType.APPLICATION_JSON).entity(body).build();
    }
}
