package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国家航天局与近地轨道基础设施竞赛 HTTP API。 */
@RestController
@RequestMapping("/api/space-agency")
public class SpaceAgencyController {

    private final SpaceAgencyService service;

    public SpaceAgencyController(SpaceAgencyService service) {
        this.service = service;
    }

    @GetMapping
    public SpaceAgencyService.SpaceState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/launch")
    public SpaceAgencyService.ActionResult launch(@RequestBody(required = false) LaunchRequest req) {
        if (req == null) return new SpaceAgencyService.ActionResult(false, "缺少航天里程碑参数", null);
        return service.launchMilestone(req.sessionId(), req.milestone());
    }

    @PostMapping("/joint-mission")
    public SpaceAgencyService.ActionResult jointMission(@RequestBody(required = false) JointRequest req) {
        if (req == null) return new SpaceAgencyService.ActionResult(false, "缺少合作对象参数", null);
        return service.launchJointMission(req.sessionId(), req.targetCivId());
    }

    public record LaunchRequest(String sessionId, String milestone) {}
    public record JointRequest(String sessionId, Long targetCivId) {}
}
