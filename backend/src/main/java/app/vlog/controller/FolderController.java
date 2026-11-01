package app.vlog.controller;

import app.vlog.dto.FolderDto;
import app.vlog.entity.Folder;
import app.vlog.service.FolderService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.List;

@Path("/folders")
@Produces(MediaType.APPLICATION_JSON)
public class FolderController {

    @Inject
    FolderService folders;

    public record FolderRequest(String name, String description, String color) {
    }

    @GET
    public List<FolderDto> list() {
        return folders.listWithStats();
    }

    @GET
    @Path("/{id}")
    public FolderDto get(@PathParam("id") long id) {
        return folders.toDto(id);
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response create(FolderRequest request) {
        Folder folder = folders.create(request == null ? null : request.name(),
                request == null ? null : request.description(),
                request == null ? null : request.color());
        return Response.status(Response.Status.CREATED).entity(folders.toDto(folder.id)).build();
    }

    @PATCH
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    public FolderDto update(@PathParam("id") long id, FolderRequest request) {
        folders.update(id, request == null ? null : request.name(),
                request == null ? null : request.description(),
                request == null ? null : request.color());
        return folders.toDto(id);
    }

    @DELETE
    @Path("/{id}")
    public Response delete(@PathParam("id") long id,
                           @QueryParam("moveVideosToTrash") @DefaultValue("false") boolean moveVideosToTrash) {
        folders.delete(id, moveVideosToTrash);
        return Response.noContent().build();
    }

    /** Creates the public link (idempotent) or rotates it with {@code ?rotate=true}. */
    @POST
    @Path("/{id}/share")
    public FolderDto share(@PathParam("id") long id,
                           @QueryParam("rotate") @DefaultValue("false") boolean rotate) {
        return folders.share(id, rotate);
    }

    /** Revokes the public link; the next request to it returns 404. */
    @DELETE
    @Path("/{id}/share")
    public FolderDto unshare(@PathParam("id") long id) {
        return folders.unshare(id);
    }
}
