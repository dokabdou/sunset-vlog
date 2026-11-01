package app.vlog.service;

import app.vlog.dto.ApiDtos.FolderStat;
import app.vlog.dto.ApiDtos.StatsDto;
import app.vlog.dto.ApiDtos.TagDto;
import app.vlog.entity.Video;
import app.vlog.entity.WatchProgress;
import io.quarkus.hibernate.orm.panache.Panache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
/** Dashboard numbers for the admin area. */
@ApplicationScoped
public class StatsService {

    @Inject
    VideoService videos;

    @Transactional
    public StatsDto dashboard() {
        long active = Video.count("deletedAt is null");
        long trashed = Video.count("deletedAt is not null");
        long favorites = Video.count("deletedAt is null and favorite = true");
        long folders = app.vlog.entity.Folder.count();
        Map<String, Long> tagCounts = videos.tagCounts();
        long totalDuration = number("select coalesce(sum(v.durationMs), 0) from Video v where v.deletedAt is null");
        long totalSize = number("select coalesce(sum(v.sizeBytes), 0) from Video v where v.deletedAt is null");
        long totalViews = number("select coalesce(sum(v.viewCount), 0) from Video v where v.deletedAt is null");
        long inProgress = WatchProgress.count("completed = false and positionMs > 5000");

        List<TagDto> topTags = tagCounts.entrySet().stream()
                .limit(14)
                .map(e -> new TagDto(e.getKey(), e.getValue()))
                .toList();

        List<FolderStat> folderStats = new ArrayList<>();
        List<Object[]> rows = Panache.getEntityManager().createQuery(
                "select v.folder.id, v.folder.name, v.folder.color, count(v), coalesce(sum(v.durationMs), 0) "
                        + "from Video v where v.deletedAt is null and v.folder is not null "
                        + "group by v.folder.id, v.folder.name, v.folder.color order by count(v) desc",
                Object[].class).getResultList();
        for (Object[] row : rows) {
            folderStats.add(new FolderStat(((Number) row[0]).longValue(), (String) row[1], (String) row[2],
                    ((Number) row[3]).longValue(), ((Number) row[4]).longValue()));
        }

        List<Video> recentEntities = Video.<Video>find(
                        "select v from Video v where v.deletedAt is null order by v.createdAt desc")
                .page(0, 8).list();

        return new StatsDto(active, folders, (long) tagCounts.size(), favorites, trashed, inProgress,
                totalDuration, totalDuration / Math.max(active, 1), totalSize, totalViews,
                topTags, folderStats, videos.mapAll(recentEntities), Instant.now());
    }

    /** Deletes tags that no longer belong to any video; returns the count. */
    @Transactional
    public long pruneOrphanTags() {
        List<app.vlog.entity.Tag> tags = app.vlog.entity.Tag.listAll();
        long removed = 0;
        for (app.vlog.entity.Tag tag : tags) {
            long used = ((Number) Panache.getEntityManager()
                    .createQuery("select count(v) from Video v join v.tags t where t = :tag and v.deletedAt is null")
                    .setParameter("tag", tag)
                    .getSingleResult()).longValue();
            if (used == 0) {
                tag.delete();
                removed++;
            }
        }
        return removed;
    }

    private static long number(String query) {
        Object result = Panache.getEntityManager().createQuery(query).getSingleResult();
        return result == null ? 0 : ((Number) result).longValue();
    }
}
