package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国家执政台 REST API：六大政策杠杆、自由颁布/废止国策、五大阶层博弈、行省直辖治理与国际暗棋。 */
@RestController
@RequestMapping("/api/governance")
public class GovernanceController {

    private final GovernanceService governanceService;

    public GovernanceController(GovernanceService governanceService) {
        this.governanceService = governanceService;
    }

    public record PolicyReq(String sessionId, String key, String value) {}
    public record DecreeReq(String sessionId, String title, String content) {}
    public record FactionReq(String sessionId, String factionId, String action) {}
    public record RenameReq(String sessionId, String name, String motto) {}
    public record CedeReq(String sessionId, long targetCivId) {}
    public record ForeignOpReq(String sessionId, String opType, long targetCivId, Long secondCivId) {}
    public record ReleaseVassalReq(String sessionId, String name) {}
    public record UltimatumReq(String sessionId, long targetCivId, String demandType, Integer regionId) {}
    public record EmergencyReq(String sessionId, String action) {}
    public record RegimeReq(String sessionId, String regime) {}

    @GetMapping
    public GovernanceService.GovernanceState getState(@RequestParam(required = false) String sessionId) {
        return governanceService.getState(sessionId);
    }

    @PostMapping("/policy")
    public GovernanceService.ActionResult updatePolicy(@RequestBody(required = false) PolicyReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.updatePolicy(req.sessionId(), req.key(), req.value());
    }

    @PostMapping("/decree")
    public GovernanceService.DecreeResult enactDecree(@RequestBody(required = false) DecreeReq req) {
        if (req == null) return new GovernanceService.DecreeResult(false, "请求体不能为空", null, null);
        return governanceService.enactDecree(req.sessionId(), req.title(), req.content());
    }

    @DeleteMapping("/decree/{id}")
    public GovernanceService.ActionResult repealDecree(@PathVariable String id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.repealDecree(sessionId, id);
    }

    @PostMapping("/faction")
    public GovernanceService.ActionResult factionAction(@RequestBody(required = false) FactionReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.factionAction(req.sessionId(), req.factionId(), req.action());
    }

    @PostMapping("/rename")
    public GovernanceService.ActionResult renameNation(@RequestBody(required = false) RenameReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.renameNation(req.sessionId(), req.name(), req.motto());
    }

    @PostMapping("/region/{id}/capital")
    public GovernanceService.ActionResult setCapital(@PathVariable int id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.setCapital(sessionId, id);
    }

    @PostMapping("/region/{id}/invest")
    public GovernanceService.ActionResult investRegion(@PathVariable int id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.investRegion(sessionId, id);
    }

    @PostMapping("/region/{id}/fortify")
    public GovernanceService.ActionResult fortifyRegion(@PathVariable int id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.fortifyRegion(sessionId, id);
    }

    @PostMapping("/region/{id}/pacify")
    public GovernanceService.ActionResult pacifyRegion(@PathVariable int id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.pacifyRegion(sessionId, id);
    }

    @PostMapping("/region/{id}/cede")
    public GovernanceService.ActionResult cedeRegion(@PathVariable int id,
            @RequestBody(required = false) CedeReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.cedeRegion(req.sessionId(), id, req.targetCivId());
    }

    @PostMapping("/foreign-op")
    public GovernanceService.ActionResult foreignOp(@RequestBody(required = false) ForeignOpReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.foreignOp(req.sessionId(), req.opType(), req.targetCivId(), req.secondCivId());
    }

    @PostMapping("/region/{id}/release-vassal")
    public GovernanceService.ActionResult releaseVassal(@PathVariable int id,
            @RequestBody(required = false) ReleaseVassalReq req) {
        String sid = req == null ? null : req.sessionId();
        String name = req == null ? null : req.name();
        return governanceService.releaseVassal(sid, id, name);
    }

    @PostMapping("/vassal/{id}/annex")
    public GovernanceService.ActionResult annexVassal(@PathVariable long id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.annexVassal(sessionId, id);
    }

    @PostMapping("/vassal/{id}/liberate")
    public GovernanceService.ActionResult liberateVassal(@PathVariable long id,
            @RequestParam(required = false) String sessionId) {
        return governanceService.liberateVassal(sessionId, id);
    }

    @PostMapping("/independence")
    public GovernanceService.ActionResult declareIndependence(@RequestParam(required = false) String sessionId) {
        return governanceService.declareIndependence(sessionId);
    }

    @PostMapping("/ultimatum")
    public GovernanceService.UltimatumResult issueUltimatum(@RequestBody(required = false) UltimatumReq req) {
        if (req == null) return new GovernanceService.UltimatumResult(false, false, false, "请求体不能为空", null);
        return governanceService.issueUltimatum(req.sessionId(), req.targetCivId(), req.demandType(), req.regionId());
    }

    @PostMapping("/emergency")
    public GovernanceService.ActionResult emergencyAction(@RequestBody(required = false) EmergencyReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.emergencyAction(req.sessionId(), req.action());
    }

    @PostMapping("/regime")
    public GovernanceService.ActionResult changeRegime(@RequestBody(required = false) RegimeReq req) {
        if (req == null) return new GovernanceService.ActionResult(false, "请求体不能为空", null);
        return governanceService.changeRegime(req.sessionId(), req.regime());
    }
}
