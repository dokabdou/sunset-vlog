package app.vlog.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank(message = "username is required") String username,
            @NotBlank(message = "password is required") String password) {
    }

    public record LoginResponse(String token, String username, Instant expiresAt, boolean mustChangePassword) {
    }

    public record MeResponse(String username, boolean mustChangePassword, Instant expiresAt, long expiresInSeconds) {
    }

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 100, message = "new password must be at least 8 characters") String newPassword) {
    }

    /** Small helper used by the settings screen. */
    public record PasswordPolicy(int minLength, String algorithm) {
        public static PasswordPolicy defaultPolicy() {
            return new PasswordPolicy(8, "BCrypt (cost 12)");
        }
    }

    /** Update payload for a video - all fields optional. */
    public record VideoUpdateRequest(
            String title,
            String description,
            Long folderId,
            List<String> tags,
            Boolean favorite) {
    }

    public record SaveProgressRequest(long positionMs, long durationMs) {
    }

    public record ResumeEntry(VideoDto video, long positionMs, long durationMs, boolean completed,
                              Instant updatedAt) {
    }
}
