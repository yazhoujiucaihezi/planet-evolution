package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 主权央行、宏观金融与战略目标 REST API。 */
@RestController
@RequestMapping("/api/macro")
public class MacroEconomyController {

    private final MacroEconomyService service;

    public MacroEconomyController(MacroEconomyService service) {
        this.service = service;
    }

    public record RateReq(String sessionId, double rate) {}
    public record PolicyReq(String sessionId, String policy) {}
    public record AmountReq(String sessionId, double amount) {}
    public record SessionReq(String sessionId) {}
    public record AllocateReq(String sessionId, String pointType) {}
    public record LoanReq(String sessionId, long targetCivId, double principal) {}
    public record GoalReq(String sessionId, String title, String metric, int targetValue) {}

    @GetMapping
    public MacroEconomyService.MacroState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/rate")
    public MacroEconomyService.ActionResult setRate(@RequestBody(required = false) RateReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.setInterestRate(req.sessionId(), req.rate());
    }

    @PostMapping("/policy")
    public MacroEconomyService.ActionResult setPolicy(@RequestBody(required = false) PolicyReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.setMonetaryPolicy(req.sessionId(), req.policy());
    }

    @PostMapping("/swf/invest")
    public MacroEconomyService.ActionResult investSwf(@RequestBody(required = false) AmountReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.investSwf(req.sessionId(), req.amount());
    }

    @PostMapping("/swf/redeem")
    public MacroEconomyService.ActionResult redeemSwf(@RequestBody(required = false) AmountReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.redeemSwf(req.sessionId(), req.amount());
    }

    @PostMapping("/stabilize")
    public MacroEconomyService.ActionResult stabilize(@RequestBody(required = false) SessionReq req) {
        return service.stabilizeCurrency(req == null ? null : req.sessionId());
    }

    @PostMapping("/allocate")
    public MacroEconomyService.ActionResult allocate(@RequestBody(required = false) AllocateReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.convertTreasuryToPoints(req.sessionId(), req.pointType());
    }

    @PostMapping("/loan")
    public MacroEconomyService.ActionResult loan(@RequestBody(required = false) LoanReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.issueSovereignLoan(req.sessionId(), req.targetCivId(), req.principal());
    }

    @PostMapping("/goal")
    public MacroEconomyService.ActionResult addGoal(@RequestBody(required = false) GoalReq req) {
        if (req == null) return new MacroEconomyService.ActionResult(false, "请求体不能为空", null);
        return service.addCustomGoal(req.sessionId(), req.title(), req.metric(), req.targetValue());
    }

    @DeleteMapping("/goal/{id}")
    public MacroEconomyService.ActionResult deleteGoal(@PathVariable String id,
            @RequestParam(required = false) String sessionId) {
        return service.deleteCustomGoal(sessionId, id);
    }
}
