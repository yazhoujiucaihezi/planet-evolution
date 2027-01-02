package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国家舆论媒体、全民公投与全球软实力外交 HTTP API。 */
@RestController
@RequestMapping("/api/media")
public class PublicOpinionMediaController {

    private final PublicOpinionMediaService service;

    public PublicOpinionMediaController(PublicOpinionMediaService service) {
        this.service = service;
    }

    @GetMapping
    public PublicOpinionMediaService.MediaState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/stance")
    public PublicOpinionMediaService.ActionResult setStance(@RequestBody(required = false) StanceRequest req) {
        if (req == null) return new PublicOpinionMediaService.ActionResult(false, "缺少媒体体制参数", null);
        return service.setMediaStance(req.sessionId(), req.stance());
    }

    @PostMapping("/referendum")
    public PublicOpinionMediaService.ActionResult referendum(@RequestBody(required = false) ReferendumRequest req) {
        if (req == null) return new PublicOpinionMediaService.ActionResult(false, "缺少公投议题", null);
        return service.holdReferendum(req.sessionId(), req.topic());
    }

    @PostMapping("/soft-power")
    public PublicOpinionMediaService.ActionResult softPower(@RequestBody(required = false) SoftPowerRequest req) {
        if (req == null) return new PublicOpinionMediaService.ActionResult(false, "缺少软实力参数", null);
        return service.launchSoftPower(req.sessionId(), req.kind(), req.targetCivId());
    }

    public record StanceRequest(String sessionId, String stance) {}
    public record ReferendumRequest(String sessionId, String topic) {}
    public record SoftPowerRequest(String sessionId, String kind, Long targetCivId) {}
}
