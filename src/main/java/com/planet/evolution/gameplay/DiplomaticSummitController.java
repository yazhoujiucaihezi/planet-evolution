package com.planet.evolution.gameplay;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国际峰会与大国斡旋停火 HTTP API。 */
@RestController
@RequestMapping("/api/summit")
public class DiplomaticSummitController {

    private final DiplomaticSummitService summitService;

    public DiplomaticSummitController(DiplomaticSummitService summitService) {
        this.summitService = summitService;
    }

    @GetMapping
    public DiplomaticSummitService.SummitState getState(@RequestParam(required = false) String sessionId) {
        return summitService.getState(sessionId);
    }

    @PostMapping("/mediate")
    public DiplomaticSummitService.ActionResult mediate(@RequestBody(required = false) MediateRequest req) {
        if (req == null) return new DiplomaticSummitService.ActionResult(false, "缺少斡旋参数", null);
        return summitService.mediateConflict(req.sessionId(), req.civAId(), req.civBId(), req.mode());
    }

    @PostMapping("/convene")
    public DiplomaticSummitService.ActionResult convene(@RequestBody(required = false) ConveneRequest req) {
        if (req == null) return summitService.conveneSummit(null, null, null, null);
        return summitService.conveneSummit(req.sessionId(), req.topic(), req.title(), req.invitedCivIds());
    }

    public record MediateRequest(String sessionId, long civAId, long civBId, String mode) {}
    public record ConveneRequest(String sessionId, String topic, String title, List<Long> invitedCivIds) {}
}
