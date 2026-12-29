package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 互动国策抉择卡接口。 */
@RestController
@RequestMapping("/api/interactive-events")
public class InteractiveEventController {

    private final InteractiveEventService service;

    public InteractiveEventController(InteractiveEventService service) {
        this.service = service;
    }

    @GetMapping("/pending")
    public InteractiveEventService.PendingResponse pending() {
        return service.getPending();
    }

    @PostMapping("/choose")
    public InteractiveEventService.ChooseResult choose(@RequestBody(required = false) ChooseReq req) {
        if (req == null) return new InteractiveEventService.ChooseResult(false, "请提供请求体", null);
        return service.choose(req.sessionId(), req.eventId(), req.optionKey());
    }

    public record ChooseReq(String sessionId, String eventId, String optionKey) {}
}
