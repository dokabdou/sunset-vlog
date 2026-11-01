package app.vlog.service;

import app.vlog.entity.AuthSession;
import app.vlog.entity.Video;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Transaction helpers for code that runs outside a JAX-RS request
 * (raw Vert.x media routes). Uses explicit new transactions so Panache never
 * depends on an active request context.
 */
@ApplicationScoped
public class MediaService {

    public record MediaRef(long id, String storageName, String thumbnailName, String mimeType,
                           String originalName, long sizeBytes, boolean deleted) {
    }

    public AuthSession validateToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return QuarkusTransaction.requiringNew().call(() -> {
            AuthSession session = AuthSession.find("tokenHash", AuthService.sha256Hex(token)).firstResult();
            if (session == null || session.isExpired()) {
                return null;
            }
            return session;
        });
    }

    public MediaRef describe(long videoId) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Video video = Video.findById(videoId);
            if (video == null) {
                return null;
            }
            return new MediaRef(video.id, video.storageName, video.thumbnailName, video.mimeType,
                    video.originalName, video.sizeBytes, video.deletedAt != null);
        });
    }

    /**
     * True when {@code token} is the share token of the folder that contains
     * the video (and the video is still visible). Used by the public media
     * routes; the token is a capability, so no session is involved.
     */
    public boolean shareAllows(String token, long videoId) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return QuarkusTransaction.requiringNew().call(() -> {
            Video video = Video.findById(videoId);
            return video != null
                    && video.deletedAt == null
                    && video.folder != null
                    && token.equals(video.folder.shareToken);
        });
    }
}
