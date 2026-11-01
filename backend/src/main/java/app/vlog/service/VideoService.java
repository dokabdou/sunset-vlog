package app.vlog.service;

import app.vlog.dto.ApiDtos.PageDto;
import app.vlog.dto.AuthDtos.ResumeEntry;
import app.vlog.dto.AuthDtos.VideoUpdateRequest;
import app.vlog.dto.VideoDto;
import app.vlog.entity.Folder;
import app.vlog.entity.Tag;
import app.vlog.entity.Video;
import app.vlog.entity.WatchProgress;
import app.vlog.web.ApiException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Query / mutation logic for videos plus entity-to-DTO mapping. */
@ApplicationScoped
public class VideoService {

    @Inject
    StorageService storage;

    public record VideoFilter(String q, Long folderId, String tag, Boolean favorite, boolean trash,
                              String sort, int page, int size) {
        public static VideoFilter empty() {
            return new VideoFilter(null, null, null, null, false, "recent", 0, 60);
        }
    }

    // ------------------------------------------------------------------
    // Reads
    // ------------------------------------------------------------------

    @Transactional
    public PageDto<VideoDto> list(VideoFilter filter) {
        Map<String, Object> params = new HashMap<>();
        String where = buildWhere(filter, params);
        String countWhere = buildCountWhere(filter, params);
        String select = "select distinct v from Video v left join v.tags t left join v.folder f where " + where;
        // Count without collection joins so each video is counted exactly once.
        String countQuery = "select count(v) from Video v where " + countWhere;
        int size = Math.min(Math.max(filter.size(), 1), 200);
        int page = Math.max(filter.page(), 0);
        List<Video> videos = Video.find(select + orderBy(filter.sort()), params).page(page, size).list();
        long total = Video.count(countQuery, params);
        return PageDto.of(mapAll(videos), total, page, size);
    }

    @Transactional
    public List<VideoDto> listAll(String sort) {
        List<Video> videos = Video.find(
                "select v from Video v where v.deletedAt is null" + orderBy(sort)).list();
        return mapAll(videos);
    }

    @Transactional
    public VideoDto get(long id) {
        return map(require(id), progressFor(id));
    }

    @Transactional
    public Video require(long id) {
        Video video = Video.findById(id);
        if (video == null) {
            throw ApiException.notFound("Video " + id + " not found");
        }
        return video;
    }

    @Transactional
    public List<VideoDto> trash() {
        List<Video> videos = Video.find("select v from Video v where v.deletedAt is not null order by v.deletedAt desc").list();
        return mapAll(videos);
    }

    @Transactional
    public List<ResumeEntry> resumeList(int limit) {
        List<WatchProgress> progress = WatchProgress.find(
                "select p from WatchProgress p join fetch p.video v "
                        + "where v.deletedAt is null and p.completed = false and p.positionMs > 2000 "
                        + "order by p.updatedAt desc", Map.of()).page(0, Math.min(limit, 30)).list();
        List<ResumeEntry> result = new ArrayList<>();
        for (WatchProgress p : progress) {
            result.add(new ResumeEntry(map(p.video, p), p.positionMs, p.durationMs, p.completed, p.updatedAt));
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    @Transactional
    public VideoDto update(long id, VideoUpdateRequest request) {
        Video video = require(id);
        if (request == null) {
            return map(video, progressFor(id));
        }
        if (request.title() != null) {
            String title = request.title().trim();
            if (title.isEmpty()) {
                throw ApiException.badRequest("Title cannot be empty");
            }
            if (title.length() > 300) {
                throw ApiException.badRequest("Title is too long (max 300)");
            }
            video.title = title;
        }
        if (request.description() != null) {
            video.description = request.description().isBlank() ? null : request.description().trim();
        }
        if (request.folderId() != null) {
            if (request.folderId() == 0L) {
                video.folder = null;
            } else {
                Folder folder = Folder.findById(request.folderId());
                if (folder == null) {
                    throw ApiException.notFound("Folder " + request.folderId() + " not found");
                }
                video.folder = folder;
            }
        }
        if (request.tags() != null) {
            video.tags.clear();
            for (String raw : request.tags()) {
                Tag tag = Tag.findOrCreate(raw);
                if (tag != null) {
                    video.tags.add(tag);
                }
            }
        }
        if (request.favorite() != null) {
            video.favorite = request.favorite();
        }
        video.updatedAt = Instant.now();
        video.persist();
        return map(video, progressFor(id));
    }

    @Transactional
    public VideoDto toggleFavorite(long id) {
        Video video = require(id);
        video.favorite = !video.favorite;
        video.updatedAt = Instant.now();
        return map(video, progressFor(id));
    }

    @Transactional
    public void softDelete(long id) {
        Video video = require(id);
        if (video.deletedAt == null) {
            video.deletedAt = Instant.now();
            video.updatedAt = Instant.now();
        }
    }

    @Transactional
    public void restore(long id) {
        Video video = require(id);
        video.deletedAt = null;
        video.updatedAt = Instant.now();
    }

    @Transactional
    public void purge(long id) {
        Video video = require(id);
        storage.deleteVideoFile(video);
        WatchProgress.delete("video.id", id);
        video.delete();
    }

    @Transactional
    public void emptyTrash() {
        for (Video video : Video.<Video>find("deletedAt is not null").list()) {
            storage.deleteVideoFile(video);
            WatchProgress.delete("video.id", video.id);
            video.delete();
        }
    }

    @Transactional
    public void recordView(long id) {
        Video.update("viewCount = viewCount + 1, updatedAt = ?1 where id = ?2", Instant.now(), id);
    }

    @Transactional
    public WatchProgress saveProgress(long id, long positionMs, long durationMs) {
        Video video = require(id);
        long position = Math.max(0, positionMs);
        long duration = durationMs > 0 ? durationMs : video.durationMs;
        WatchProgress progress = WatchProgress.forVideo(id);
        if (progress == null) {
            progress = new WatchProgress();
            progress.video = video;
        }
        if (duration > 0) {
            position = Math.min(position, duration);
        }
        progress.positionMs = position;
        progress.durationMs = duration > 0 ? duration : progress.durationMs;
        progress.completed = duration > 0 && position >= duration - 4000;
        progress.updatedAt = Instant.now();
        progress.persist();
        return progress;
    }

    @Transactional
    public void clearProgress(long id) {
        WatchProgress.delete("video.id", id);
    }

    public record ReindexResult(int processed, int thumbnails, int failed) {
    }

    /** Regenerates thumbnails and probes every video again (admin maintenance). */
    @Transactional
    public ReindexResult reindexAll() {
        int processed = 0;
        int thumbnails = 0;
        int failed = 0;
        for (Video video : Video.<Video>listAll()) {
            processed++;
            try {
                java.nio.file.Path file = storage.videoPath(video);
                if (!java.nio.file.Files.isRegularFile(file)) {
                    failed++;
                    continue;
                }
                StorageService.MediaInfo info = storage.probe(file);
                if (info.durationMs() > 0) {
                    video.durationMs = info.durationMs();
                    video.width = info.width();
                    video.height = info.height();
                }
                String thumb = storage.createThumbnail(file, video.durationMs);
                if (thumb != null) {
                    storage.deleteThumbnail(video.thumbnailName);
                    video.thumbnailName = thumb;
                    thumbnails++;
                }
                video.updatedAt = Instant.now();
            } catch (RuntimeException e) {
                failed++;
            }
        }
        return new ReindexResult(processed, thumbnails, failed);
    }

    // ------------------------------------------------------------------
    // Mapping
    // ------------------------------------------------------------------

    @Transactional
    public VideoDto map(Video video) {
        return map(video, progressFor(video.id));
    }

    public VideoDto map(Video video, WatchProgress progress) {
        List<String> tags = video.tags == null ? List.of()
                : video.tags.stream().map(t -> t.name).sorted().collect(Collectors.toList());
        Folder folder = video.folder;
        long resume = progress == null ? 0 : progress.positionMs;
        boolean completed = progress != null && progress.completed;
        return new VideoDto(
                video.id,
                video.title,
                video.description,
                folder == null ? null : folder.id,
                folder == null ? null : folder.name,
                folder == null ? null : folder.color,
                tags,
                video.durationMs,
                video.width,
                video.height,
                video.sizeBytes,
                video.mimeType,
                video.originalName,
                video.viewCount,
                video.favorite,
                video.deletedAt != null,
                video.contentHash,
                resume,
                completed,
                video.createdAt,
                video.updatedAt,
                "/media/" + video.id + "/stream",
                video.thumbnailName == null ? null : "/media/" + video.id + "/thumbnail");
    }

    public List<VideoDto> mapAll(List<Video> videos) {
        if (videos.isEmpty()) {
            return List.of();
        }
        List<Long> ids = videos.stream().map(v -> v.id).filter(Objects::nonNull).toList();
        Map<Long, WatchProgress> progress = new HashMap<>();
        if (!ids.isEmpty()) {
            for (WatchProgress p : WatchProgress.<WatchProgress>find("video.id in ?1", ids).list()) {
                progress.put(p.video.id, p);
            }
        }
        return videos.stream().map(v -> map(v, progress.get(v.id))).toList();
    }

    public WatchProgress progressFor(Long videoId) {
        return videoId == null ? null : WatchProgress.forVideo(videoId);
    }

    // ------------------------------------------------------------------
    // Query helpers
    // ------------------------------------------------------------------

    private String buildWhere(VideoFilter filter, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(filter.trash() ? "v.deletedAt is not null" : "v.deletedAt is null");
        if (filter.q() != null && !filter.q().isBlank()) {
            where.append(" and (lower(v.title) like :q or lower(coalesce(v.description, '')) like :q")
                    .append(" or lower(coalesce(f.name, '')) like :q")
                    .append(" or exists (select 1 from Video sv join sv.tags st where sv = v and st.name like :q))");
            params.put("q", "%" + filter.q().trim().toLowerCase() + "%");
        }
        if (filter.folderId() != null) {
            where.append(" and f.id = :folderId");
            params.put("folderId", filter.folderId());
        }
        if (filter.tag() != null && !filter.tag().isBlank()) {
            where.append(" and t.name = :tag");
            params.put("tag", Tag.normalise(filter.tag()));
        }
        if (filter.favorite() != null) {
            where.append(" and v.favorite = :favorite");
            params.put("favorite", filter.favorite());
        }
        return where.toString();
    }

    /**
     * WHERE clause for the count query. Uses correlated EXISTS subqueries
     * instead of collection joins so each video is counted exactly once.
     */
    private String buildCountWhere(VideoFilter filter, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(filter.trash() ? "v.deletedAt is not null" : "v.deletedAt is null");
        if (filter.q() != null && !filter.q().isBlank()) {
            where.append(" and (lower(v.title) like :q or lower(coalesce(v.description, '')) like :q")
                    .append(" or exists (select 1 from Folder fo where fo = v.folder and lower(fo.name) like :q)")
                    .append(" or exists (select 1 from Video sv join sv.tags st where sv = v and st.name like :q))");
            params.put("q", "%" + filter.q().trim().toLowerCase() + "%");
        }
        if (filter.folderId() != null) {
            where.append(" and v.folder.id = :folderId");
            params.put("folderId", filter.folderId());
        }
        if (filter.tag() != null && !filter.tag().isBlank()) {
            where.append(" and exists (select 1 from Video tv join tv.tags tt where tv = v and tt.name = :tag)");
            params.put("tag", Tag.normalise(filter.tag()));
        }
        if (filter.favorite() != null) {
            where.append(" and v.favorite = :favorite");
            params.put("favorite", filter.favorite());
        }
        return where.toString();
    }

    private String orderBy(String sort) {
        return switch (sort == null ? "" : sort) {
            case "oldest" -> " order by v.createdAt asc, v.id asc";
            case "title" -> " order by lower(v.title) asc, v.id asc";
            case "duration" -> " order by v.durationMs desc, v.id desc";
            case "shortest" -> " order by v.durationMs asc, v.id asc";
            case "views" -> " order by v.viewCount desc, v.id desc";
            case "deleted" -> " order by v.deletedAt desc";
            default -> " order by v.createdAt desc, v.id desc";
        };
    }

    /** Sorted tag clouds (name -> count) for search suggestions. */
    public Map<String, Long> tagCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        List<Object[]> rows = io.quarkus.hibernate.orm.panache.Panache.getEntityManager().createQuery(
                "select t.name, count(v) from Video v join v.tags t where v.deletedAt is null "
                        + "group by t.name order by count(v) desc, t.name", Object[].class).getResultList();
        for (Object[] row : rows) {
            counts.put((String) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    /** All tags used by at least one video, highest count first. */
    public List<String> allTags() {
        return tagCounts().keySet().stream().toList();
    }

    public static List<String> sortNames(Collection<Tag> tags) {
        return tags.stream().map(t -> t.name).sorted(Comparator.naturalOrder()).toList();
    }
}
