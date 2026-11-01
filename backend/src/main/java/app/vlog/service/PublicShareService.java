package app.vlog.service;

import app.vlog.dto.ApiDtos.PageDto;
import app.vlog.dto.PublicDtos.PublicVideoDto;
import app.vlog.dto.PublicDtos.SharedFolderDto;
import app.vlog.entity.Folder;
import app.vlog.entity.Video;
import app.vlog.web.ApiException;
import io.quarkus.hibernate.orm.panache.Panache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Read-only access to a folder that its owner has published.
 *
 * <p>Security model: the folder's {@code shareToken} (128 random bits) is the
 * capability. Only videos directly inside that folder are exposed; the rest of
 * the library, the folder list, search and the admin API all stay behind the
 * normal session. Revoking the token invalidates every link and media URL at
 * once.
 */
@ApplicationScoped
public class PublicShareService {

    private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{32}");

    @Transactional
    public SharedFolderDto folder(String token, int page, int size) {
        Folder folder = requireShared(token);
        Object[] aggregate = Panache.getEntityManager()
                .createQuery("select count(v), coalesce(sum(v.durationMs), 0) from Video v "
                        + "where v.folder = :folder and v.deletedAt is null", Object[].class)
                .setParameter("folder", folder)
                .getSingleResult();
        long count = aggregate == null ? 0 : ((Number) aggregate[0]).longValue();
        long duration = aggregate == null ? 0 : ((Number) aggregate[1]).longValue();
        return new SharedFolderDto(folder.name, folder.description, folder.color, count, duration,
                folder.createdAt, page(folder, page, size));
    }

    @Transactional
    public PageDto<PublicVideoDto> videos(String token, int page, int size) {
        return page(requireShared(token), page, size);
    }

    /** Counts a view from a guest; only for videos inside the shared folder. */
    @Transactional
    public void recordView(String token, long videoId) {
        Folder folder = requireShared(token);
        Video video = Video.findById(videoId);
        if (video == null || video.deletedAt != null || video.folder == null
                || !video.folder.id.equals(folder.id)) {
            throw ApiException.notFound("Video not found in this shared folder");
        }
        video.viewCount++;
        video.updatedAt = Instant.now();
    }

    /** Used by the raw media routes: is this video streamable with this token? */
    @Transactional
    public boolean allows(String token, long videoId) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            return false;
        }
        Video video = Video.findById(videoId);
        return video != null && video.deletedAt == null && video.folder != null
                && token.equals(video.folder.shareToken);
    }

    private PageDto<PublicVideoDto> page(Folder folder, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        List<Video> videos = Video.find(
                        "select v from Video v where v.folder = ?1 and v.deletedAt is null "
                                + "order by v.createdAt desc, v.id desc", folder)
                .page(safePage, safeSize)
                .list();
        long total = Video.count("folder = ?1 and deletedAt is null", folder);
        return PageDto.of(videos.stream().map(video -> map(video, folder.shareToken)).toList(),
                total, safePage, safeSize);
    }

    private static PublicVideoDto map(Video video, String token) {
        String base = "/media/share/" + token + "/" + video.id;
        List<String> tags = video.tags == null ? List.of()
                : video.tags.stream().map(tag -> tag.name).sorted().toList();
        return new PublicVideoDto(video.id, video.title, video.description, tags, video.durationMs,
                video.width, video.height, video.viewCount, video.createdAt,
                base + "/stream",
                video.thumbnailName == null ? null : base + "/thumbnail");
    }

    private Folder requireShared(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw ApiException.notFound("This shared folder does not exist or is no longer shared");
        }
        Folder folder = Folder.find("shareToken", token).firstResult();
        if (folder == null) {
            throw ApiException.notFound("This shared folder does not exist or is no longer shared");
        }
        return folder;
    }
}
