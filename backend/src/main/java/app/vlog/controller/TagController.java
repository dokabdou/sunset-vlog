package app.vlog.controller;

import app.vlog.dto.ApiDtos.TagDto;
import app.vlog.service.TagService;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

@Path("/tags")
@Produces(MediaType.APPLICATION_JSON)
public class TagController {

    @Inject
    TagService tags;

    @GET
    public List<TagDto> list() {
        return tags.list();
    }
}
