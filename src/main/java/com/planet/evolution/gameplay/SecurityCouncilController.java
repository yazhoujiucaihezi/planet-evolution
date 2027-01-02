package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 行星安理会（五常否决权、多边制裁、维和授权与全球宪章）HTTP API。 */
@RestController
@RequestMapping("/api/security-council")
public class SecurityCouncilController {

    private final SecurityCouncilService service;

    public SecurityCouncilController(SecurityCouncilService service) {
        this.service = service;
    }

    @GetMapping
    public SecurityCouncilService.CouncilState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/propose")
    public SecurityCouncilService.ActionResult propose(@RequestBody(required = false) ProposeRequest req) {
        if (req == null) return new SecurityCouncilService.ActionResult(false, "缺少决议参数", null);
        return service.proposeResolution(req.sessionId(), req.type(), req.targetCivId(), req.customTitle());
    }

    @PostMapping("/lobby")
    public SecurityCouncilService.ActionResult lobby(@RequestBody(required = false) TargetRequest req) {
        if (req == null) return new SecurityCouncilService.ActionResult(false, "缺少拉票对象参数", null);
        return service.lobbyVote(req.sessionId(), req.targetCivId());
    }

    @PostMapping("/lift-sanction")
    public SecurityCouncilService.ActionResult liftSanction(@RequestBody(required = false) TargetRequest req) {
        if (req == null) return new SecurityCouncilService.ActionResult(false, "缺少制裁对象参数", null);
        return service.liftSanction(req.sessionId(), req.targetCivId());
    }

    public record ProposeRequest(String sessionId, String type, Long targetCivId, String customTitle) {}
    public record TargetRequest(String sessionId, Long targetCivId) {}
}
