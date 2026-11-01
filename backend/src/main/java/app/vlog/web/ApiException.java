package app.vlog.web;

import jakarta.ws.rs.core.Response;

/** Simple application exception carrying an HTTP status. */
public class ApiException extends RuntimeException {

    private final int status;

    public ApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }

    public static ApiException badRequest(String message) {
        return new ApiException(Response.Status.BAD_REQUEST.getStatusCode(), message);
    }

    public static ApiException notFound(String message) {
        return new ApiException(Response.Status.NOT_FOUND.getStatusCode(), message);
    }

    public static ApiException conflict(String message) {
        return new ApiException(Response.Status.CONFLICT.getStatusCode(), message);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(Response.Status.UNAUTHORIZED.getStatusCode(), message);
    }

    public static ApiException tooLarge(String message) {
        return new ApiException(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), message);
    }
}
