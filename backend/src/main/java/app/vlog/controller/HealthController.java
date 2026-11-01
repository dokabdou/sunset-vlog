package app.vlog.controller;

import app.vlog.service.StorageService;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Public liveness probe (no auth) used by the UI splash screen. */
@Path("/health")
@Produces(MediaType.APPLICATION_JSON)
public class HealthController {

    @Inject
    StorageService storage;

    @GET
    @Transactional
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("app", "sunset-vlog");
        body.put("time", Instant.now());
        body.put("videos", app.vlog.entity.Video.count("deletedAt is null"));
        body.put("ffmpeg", storage.ffmpegAvailable());
        body.put("dataDir", storage.dataDir().toString());
        return body;
    }
}
