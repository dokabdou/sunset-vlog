package app.vlog.controller;

import app.vlog.dto.ApiDtos.ImportResultDto;
import app.vlog.dto.UploadDtos.CompleteUploadRequest;
import app.vlog.dto.UploadDtos.StartUploadRequest;
import app.vlog.dto.UploadDtos.UploadStatusDto;
import app.vlog.service.UploadService;
import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Resumable upload endpoint used by the import page.
 *
 * <ol>
 *   <li>{@code POST /uploads} - declare the file and get an upload id.</li>
 *   <li>{@code PUT /uploads/{id}/chunks?offset=N} - append one chunk, repeatedly.</li>
 *   <li>{@code POST /uploads/{id}/complete} - import the assembled file.</li>
 * </ol>
 *
 * {@code GET /uploads/{id}} returns how many bytes the server already has, so a
 * client can resume after a reload, and {@code DELETE /uploads/{id}} discards a
 * session.
 */
@Path("/uploads")
@Produces(MediaType.APPLICATION_JSON)
@Blocking
public class UploadController {

    @Inject
    UploadService uploads;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public UploadStatusDto start(StartUploadRequest request) {
        return uploads.start(request);
    }

    @GET
    @Path("/{id}")
    public UploadStatusDto status(@PathParam("id") String id) {
        return uploads.status(id);
    }

    @PUT
    @Path("/{id}/chunks")
    @Consumes(MediaType.APPLICATION_OCTET_STREAM)
    public UploadStatusDto append(@PathParam("id") String id,
                                  @QueryParam("offset") Long offset,
                                  byte[] data) {
        return uploads.append(id, offset, data);
    }

    @POST
    @Path("/{id}/complete")
    @Consumes(MediaType.APPLICATION_JSON)
    public ImportResultDto complete(@PathParam("id") String id, CompleteUploadRequest request) {
        return uploads.complete(id, request);
    }

    @DELETE
    @Path("/{id}")
    public Response abort(@PathParam("id") String id) {
        uploads.abort(id);
        return Response.noContent().build();
    }
}
