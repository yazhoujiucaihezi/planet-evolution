package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国家每日简报与年度国情咨文 HTTP API。 */
@RestController
@RequestMapping("/api/state-of-union")
public class StateOfUnionController {

    private final StateOfUnionService service;

    public StateOfUnionController(StateOfUnionService service) {
        this.service = service;
    }

    @GetMapping
    public StateOfUnionService.BriefingState getBriefing(@RequestParam(required = false) String sessionId) {
        return service.getBriefing(sessionId);
    }

    @PostMapping("/address")
    public StateOfUnionService.ActionResult deliverAddress(@RequestBody(required = false) AddressRequest req) {
        if (req == null) return new StateOfUnionService.ActionResult(false, "缺少国情咨文参数", null);
        return service.deliverAddress(req.sessionId(), req.focus(), req.theme());
    }

    public record AddressRequest(String sessionId, String focus, String theme) {}
}
