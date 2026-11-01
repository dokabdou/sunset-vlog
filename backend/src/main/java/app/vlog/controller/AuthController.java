package app.vlog.controller;

import app.vlog.dto.AuthDtos.ChangePasswordRequest;
import app.vlog.dto.AuthDtos.LoginRequest;
import app.vlog.dto.AuthDtos.LoginResponse;
import app.vlog.dto.AuthDtos.MeResponse;
import app.vlog.entity.AuthSession;
import app.vlog.service.AuthService;
import app.vlog.web.AuthFilter;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/auth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class AuthController {

    @Inject
    AuthService auth;

    @POST
    @Path("/login")
    public LoginResponse login(@Valid LoginRequest request, @Context HttpHeaders headers) {
        String agent = headers.getHeaderString("User-Agent");
        LoginResponse response = auth.login(request, truncate(agent));
        return response;
    }

    @POST
    @Path("/logout")
    public Response logout(@Context ContainerRequestContext context) {
        String token = (String) context.getProperty(AuthFilter.TOKEN_PROPERTY);
        auth.logout(token);
        return Response.noContent().build();
    }

    @GET
    @Path("/me")
    public MeResponse me(@Context ContainerRequestContext context) {
        return auth.me((AuthSession) context.getProperty(AuthFilter.SESSION_PROPERTY));
    }

    @POST
    @Path("/password")
    public LoginResponse changePassword(@Valid ChangePasswordRequest request,
                                        @Context ContainerRequestContext context,
                                        @Context HttpHeaders headers) {
        String token = (String) context.getProperty(AuthFilter.TOKEN_PROPERTY);
        return auth.changePassword(token, request, truncate(headers.getHeaderString("User-Agent")));
    }

    private static String truncate(String agent) {
        if (agent == null) {
            return null;
        }
        return agent.length() > 240 ? agent.substring(0, 240) : agent;
    }
}
