package app.vlog.service;

import app.vlog.entity.Folder;
import app.vlog.entity.Video;
import app.vlog.web.ApiException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

import java.util.List;

@ApplicationScoped
public class FolderService {

    @Transactional
    public List<Folder> list() {
        return Folder.listOrdered();
    }

    @Transactional
    public Folder require(long id) {
        Folder folder = Folder.findById(id);
        if (folder == null) {
            throw ApiException.notFound("Folder " + id + " not found");
        }
        return folder;
    }

    @Transactional
    public Folder create(String name, String description, String color) {
        String trimmed = validateName(name);
        if (Folder.findByName(trimmed) != null) {
            throw ApiException.conflict("A folder called '" + trimmed + "' already exists");
        }
        Folder folder = new Folder();
        folder.name = trimmed;
        folder.description = description;
        folder.color = normaliseColor(color);
        folder.persist();
        return folder;
    }

    @Transactional
    public Folder update(long id, String name, String description, String color) {
        Folder folder = require(id);
        if (name != null) {
            String trimmed = validateName(name);
            Folder existing = Folder.findByName(trimmed);
            if (existing != null && existing.id != folder.id) {
                throw ApiException.conflict("A folder called '" + trimmed + "' already exists");
            }
            folder.name = trimmed;
        }
        if (description != null) {
            folder.description = description.isBlank() ? null : description.trim();
        }
        if (color != null) {
            folder.color = normaliseColor(color);
        }
        return folder;
    }

    /**
     * Deletes a folder. Videos are kept and simply detached, unless
     * {@code moveVideosToTrash} is set.
     */
    @Transactional
    public void delete(long id, boolean moveVideosToTrash) {
        Folder folder = require(id);
        long moved = 0;
        if (moveVideosToTrash) {
            moved = Video.update("deletedAt = ?1, updatedAt = ?1 where folder = ?2 and deletedAt is null",
                    java.time.Instant.now(), folder);
        }
        Video.update("folder = null where folder = ?1", folder);
        folder.delete();
        if (moved > 0) {
            // nothing else to do; the count is reported by the controller
        }
    }

    /** Returns the folder with this name, creating it when needed. */
    @Transactional
    public Folder ensure(String name, String description, String color) {
        if (name == null || name.isBlank()) {
            throw ApiException.badRequest("Folder name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 120) {
            trimmed = trimmed.substring(0, 120);
        }
        Folder existing = Folder.findByName(trimmed);
        if (existing != null) {
            if (existing.description == null && description != null && !description.isBlank()) {
                existing.description = description;
            }
            if (color != null && color.matches("#[0-9a-fA-F]{6}")) {
                existing.color = color.toLowerCase(java.util.Locale.ROOT);
            }
            return existing;
        }
        Folder folder = new Folder();
        folder.name = trimmed;
        folder.description = description;
        folder.color = normaliseColor(color);
        folder.persist();
        return folder;
    }

    /** Folder grid payload: every folder with counts and a cover video. */
    @Transactional
    public List<app.vlog.dto.FolderDto> listWithStats() {
        java.util.List<Folder> all = Folder.listOrdered();
        java.util.Map<Long, Object[]> aggregates = new java.util.HashMap<>();
        for (Object[] row : stats()) {
            aggregates.put(((Number) row[0]).longValue(), row);
        }
        java.util.List<app.vlog.dto.FolderDto> result = new java.util.ArrayList<>();
        for (Folder folder : all) {
            Object[] row = aggregates.get(folder.id);
            long count = row == null ? 0 : ((Number) row[1]).longValue();
            long duration = row == null ? 0 : ((Number) row[2]).longValue();
            result.add(new app.vlog.dto.FolderDto(folder.id, folder.name, folder.description, folder.color,
                    count, duration, latestVideoIn(folder.id), folder.createdAt, folder.shareToken));
        }
        return result;
    }

    @Transactional
    public app.vlog.dto.FolderDto toDto(long id) {
        Folder folder = require(id);
        Object[] row = io.quarkus.hibernate.orm.panache.Panache.getEntityManager().createQuery(
                        "select count(v), coalesce(sum(v.durationMs), 0) from Video v "
                                + "where v.folder.id = :id and v.deletedAt is null", Object[].class)
                .setParameter("id", id)
                .getSingleResult();
        long count = row == null ? 0 : ((Number) row[0]).longValue();
        long duration = row == null ? 0 : ((Number) row[1]).longValue();
        return new app.vlog.dto.FolderDto(folder.id, folder.name, folder.description, folder.color,
                count, duration, latestVideoIn(folder.id), folder.createdAt, folder.shareToken);
    }

    /**
     * Publishes the folder: the returned DTO carries the token used by the
     * public {@code /s/<token>} page. Calling it again keeps the current link
     * unless {@code rotate} is set, which invalidates the previous one.
     */
    @Transactional
    public app.vlog.dto.FolderDto share(long id, boolean rotate) {
        Folder folder = require(id);
        if (folder.shareToken == null || rotate) {
            folder.shareToken = newShareToken();
            folder.sharedAt = java.time.Instant.now();
        }
        return toDto(id);
    }

    /** Revokes the public link. The folder and its videos stay private to the owner. */
    @Transactional
    public app.vlog.dto.FolderDto unshare(long id) {
        Folder folder = require(id);
        folder.shareToken = null;
        folder.sharedAt = null;
        return toDto(id);
    }

    private static String newShareToken() {
        String token;
        do {
            token = java.util.UUID.randomUUID().toString().replace("-", "");
        } while (Folder.count("shareToken", token) > 0);
        return token;
    }

    /** Aggregated view used by the folder grid. */
    @Transactional
    public List<Object[]> stats() {
        return io.quarkus.hibernate.orm.panache.Panache.getEntityManager().createQuery(
                "select v.folder.id, count(v), coalesce(sum(v.durationMs), 0), max(v.createdAt) "
                        + "from Video v where v.deletedAt is null and v.folder is not null "
                        + "group by v.folder.id", Object[].class).getResultList();
    }

    @Transactional
    public Long latestVideoIn(long folderId) {
        List<Video> videos = Video.find("select v from Video v where v.folder.id = ?1 and v.deletedAt is null "
                + "order by v.createdAt desc, v.id desc", folderId).page(0, 1).list();
        return videos.isEmpty() ? null : videos.get(0).id;
    }

    @Transactional
    public Folder find(long id) {
        return Folder.findById(id);
    }

    private static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) {
            throw new ApiException(Response.Status.BAD_REQUEST.getStatusCode(), "Folder name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 120) {
            throw ApiException.badRequest("Folder name is too long (max 120)");
        }
        return trimmed;
    }

    private static String normaliseColor(String color) {
        if (color == null || color.isBlank()) {
            return "#ff7a29";
        }
        String c = color.trim();
        if (!c.matches("#[0-9a-fA-F]{6}")) {
            throw ApiException.badRequest("Colour must look like #ff7a29");
        }
        return c.toLowerCase(java.util.Locale.ROOT);
    }
}
