package app.vlog.web;

import app.vlog.entity.AuthSession;
import app.vlog.service.AuthService;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

import java.util.Set;

/**
 * Guards every {@code /api/**} endpoint except login and health checks.
 * Accepts the session token as a bearer header, a query parameter (used by
 * {@code <video>} / {@code <img>} tags) or a cookie.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
public class AuthFilter implements ContainerRequestFilter {

    public static final String SESSION_PROPERTY = "vlog.session";
    public static final String TOKEN_PROPERTY = "vlog.token";

    private static final Set<String> PUBLIC_PATHS = Set.of(
            "auth/login", "health", "openapi", "openapi/", "docs");

    @Inject
    AuthService authService;

    @Override
    public void filter(ContainerRequestContext context) {
        if ("OPTIONS".equalsIgnoreCase(context.getMethod())) {
            return;
        }
        String path = context.getUriInfo().getPath();
        String normalised = path.startsWith("/") ? path.substring(1) : path;
        if (normalised.isEmpty()
                || PUBLIC_PATHS.contains(normalised)
                || normalised.startsWith("openapi")
                // Shared-folder endpoints validate the folder token themselves.
                || normalised.equals("public")
                || normalised.startsWith("public/")) {
            return;
        }
        String token = extractToken(context);
        AuthSession session = authService.validate(token);
        if (session == null) {
            context.abortWith(Response.status(Response.Status.UNAUTHORIZED)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(new ApiExceptionMappers.ErrorBody("unauthorized",
                            "Login required", 401, java.time.Instant.now()))
                    .build());
            return;
        }
        context.setProperty(SESSION_PROPERTY, session);
        context.setProperty(TOKEN_PROPERTY, token);
    }

    static String extractToken(ContainerRequestContext context) {
        String header = context.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (header != null) {
            String trimmed = header.trim();
            if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String value = trimmed.substring(7).trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        String queryToken = context.getUriInfo().getQueryParameters().getFirst("token");
        if (queryToken != null && !queryToken.isBlank()) {
            return queryToken;
        }
        var cookies = context.getCookies();
        if (cookies != null) {
            var cookie = cookies.get("vlog_token");
            if (cookie != null && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /** Shared helper for the raw Vert.x media routes. */
    public static String tokenFromRequest(HttpServerRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String value = header.substring(7).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        String queryToken = request.getParam("token");
        if (queryToken != null && !queryToken.isBlank()) {
            return queryToken;
        }
        String cookie = request.getHeader("Cookie");
        if (cookie != null) {
            for (String part : cookie.split(";")) {
                String[] kv = part.trim().split("=", 2);
                if (kv.length == 2 && "vlog_token".equals(kv[0])) {
                    return kv[1];
                }
            }
        }
        return null;
    }
}
