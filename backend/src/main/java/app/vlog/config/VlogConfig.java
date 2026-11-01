package app.vlog.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * Typed access to the {@code vlog.*} configuration namespace.
 * Every value can be overridden by environment variables, e.g.
 * {@code VLOG_ADMIN_PASSWORD} or {@code VLOG_DATA_DIR}.
 */
@ConfigMapping(prefix = "vlog")
public interface VlogConfig {

    /** Root directory that holds the database, media and thumbnails. */
    String dataDir();

    Media media();

    Admin admin();

    /** How long a login session stays valid. */
    @WithDefault("336")
    int sessionTtlHours();

    @WithDefault("ffmpeg")
    String ffmpegCommand();

    @WithDefault("ffprobe")
    String ffprobeCommand();

    /** Hard ceiling for archive / video imports, in bytes. */
    @WithDefault("4294967296")
    long importMaxFileSize();

    Upload upload();

    interface Upload {
        /**
         * Preferred chunk size advertised to clients, in MiB. Deliberately
         * small: a chunk must upload inside the timeouts of the proxies people
         * put in front of this app (Cloudflare caps a request at 100 s).
         */
        @WithDefault("4")
        int chunkSizeMb();

        /** Largest chunk body the API will accept, in MiB (protects the heap). */
        @WithDefault("32")
        int maxChunkMb();

        /** How long an unfinished (resumable) upload is kept, in hours. */
        @WithDefault("24")
        int sessionTtlHours();
    }

    interface Media {
        String videoDir();

        String thumbDir();

        @WithDefault("720")
        int thumbWidth();

        @WithDefault("3")
        int thumbQuality();
    }

    interface Admin {
        String username();

        String password();
    }
}
