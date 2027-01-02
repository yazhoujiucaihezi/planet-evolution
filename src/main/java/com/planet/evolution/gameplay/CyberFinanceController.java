package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 央行数字货币（CBDC）、国家算力、本币互换、网络司令部与 SWIFT 金融战 HTTP API。 */
@RestController
@RequestMapping("/api/cyber-finance")
public class CyberFinanceController {

    private final CyberFinanceService service;

    public CyberFinanceController(CyberFinanceService service) {
        this.service = service;
    }

    @GetMapping
    public CyberFinanceService.CyberState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/cbdc")
    public CyberFinanceService.ActionResult toggleCbdc(@RequestBody(required = false) ToggleRequest req) {
        if (req == null) return new CyberFinanceService.ActionResult(false, "缺少 CBDC 开关参数", null);
        return service.toggleCbdc(req.sessionId(), req.enabled());
    }

    @PostMapping("/upgrade-compute")
    public CyberFinanceService.ActionResult upgradeCompute(@RequestBody(required = false) SessionRequest req) {
        return service.upgradeCompute(req != null ? req.sessionId() : null);
    }

    @PostMapping("/swap")
    public CyberFinanceService.ActionResult signSwap(@RequestBody(required = false) TargetRequest req) {
        if (req == null) return new CyberFinanceService.ActionResult(false, "缺少互换对象参数", null);
        return service.signCbdcSwap(req.sessionId(), req.targetCivId());
    }

    @PostMapping("/op")
    public CyberFinanceService.ActionResult launchOp(@RequestBody(required = false) OpRequest req) {
        if (req == null) return new CyberFinanceService.ActionResult(false, "缺少网电/金融行动参数", null);
        return service.launchOp(req.sessionId(), req.kind(), req.targetCivId());
    }

    @PostMapping("/lift-freeze")
    public CyberFinanceService.ActionResult liftFreeze(@RequestBody(required = false) TargetRequest req) {
        if (req == null) return new CyberFinanceService.ActionResult(false, "缺少解冻目标参数", null);
        return service.liftFreeze(req.sessionId(), req.targetCivId());
    }

    public record ToggleRequest(String sessionId, boolean enabled) {}
    public record SessionRequest(String sessionId) {}
    public record TargetRequest(String sessionId, Long targetCivId) {}
    public record OpRequest(String sessionId, String kind, Long targetCivId) {}
}
