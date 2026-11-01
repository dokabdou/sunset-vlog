package app.vlog.controller;

import app.vlog.service.PublicShareService;
import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Unauthenticated endpoints for shared folders.
 *
 * <p>Everything here is scoped by the folder's unguessable {@code shareToken};
 * {@link app.vlog.web.AuthFilter} lets {@code /api/public/**} through without a
 * session, and every method re-validates the token.
 */
@Path("/public")
@Produces(MediaType.APPLICATION_JSON)
@Blocking
public class PublicController {

    @Inject
    PublicShareService shares;

    @GET
    @Path("/folders/{token}")
    public Response folder(@PathParam("token") String token,
                           @QueryParam("page") @DefaultValue("0") int page,
                           @QueryParam("size") @DefaultValue("24") int size) {
        return Response.ok(shares.folder(token, page, size))
                .header("Cache-Control", "no-store")
                .build();
    }

    @GET
    @Path("/folders/{token}/videos")
    public Response videos(@PathParam("token") String token,
                           @QueryParam("page") @DefaultValue("0") int page,
                           @QueryParam("size") @DefaultValue("24") int size) {
        return Response.ok(shares.videos(token, page, size))
                .header("Cache-Control", "no-store")
                .build();
    }

    @POST
    @Path("/folders/{token}/videos/{id}/view")
    public Response view(@PathParam("token") String token, @PathParam("id") long id) {
        shares.recordView(token, id);
        return Response.noContent().build();
    }
}
