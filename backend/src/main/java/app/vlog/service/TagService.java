package app.vlog.service;

import app.vlog.dto.ApiDtos.TagDto;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.util.List;
import java.util.Map;

@ApplicationScoped
public class TagService {

    @Inject
    VideoService videos;

    @Transactional
    public List<TagDto> list() {
        Map<String, Long> counts = videos.tagCounts();
        return counts.entrySet().stream().map(e -> new TagDto(e.getKey(), e.getValue())).toList();
    }
}
