package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Wave 3 玩法 REST 接口：天道/造物主神迹(#14)、史诗终局天灾(#15)、四维文明六胜利(#16)。 */
@RestController
public class GameplayWave3Controller {

    private final GodCrisisVictoryService service;

    public GameplayWave3Controller(GodCrisisVictoryService service) {
        this.service = service;
    }

    // ==================== #14 天道/造物主模式 ====================

    @GetMapping("/api/god/state")
    public GodCrisisVictoryService.GodState godState(@RequestParam(required = false) String sessionId) {
        return service.getGodState(sessionId);
    }

    @PostMapping("/api/god/toggle")
    public GodCrisisVictoryService.GodState toggleGod(@RequestBody ToggleReq req) {
        return service.toggleGodMode(req.sessionId(), req.enabled());
    }

    @PostMapping("/api/god/miracle")
    public GodCrisisVictoryService.MiracleResult castMiracle(@RequestBody MiracleReq req) {
        return service.castMiracle(req.sessionId(), req.miracleType(), req.regionId(), req.targetCivId());
    }

    // ==================== #15 史诗终局天灾 ====================

    @GetMapping("/api/crisis")
    public GodCrisisVictoryService.CrisisState crisis() {
        return service.getCrisisState();
    }

    @PostMapping("/api/crisis/trigger")
    public GodCrisisVictoryService.CrisisActionResult triggerCrisis(@RequestBody TriggerCrisisReq req) {
        return service.triggerCrisis(req.sessionId(), req.crisisType());
    }

    @PostMapping("/api/crisis/respond")
    public GodCrisisVictoryService.CrisisActionResult respondCrisis(@RequestBody RespondCrisisReq req) {
        return service.respondCrisis(req.sessionId(), req.response());
    }

    // ==================== #16 四维胜利 ====================

    @GetMapping("/api/victory")
    public GodCrisisVictoryService.VictoryState victory(@RequestParam(required = false) String sessionId) {
        return service.getVictoryState(sessionId);
    }

    @PostMapping("/api/victory/colony-ship")
    public GodCrisisVictoryService.ColonyShipResult launchColonyShip(@RequestBody ColonyShipReq req) {
        return service.launchColonyShip(req == null ? null : req.sessionId());
    }

    public record ToggleReq(String sessionId, Boolean enabled) {}
    public record MiracleReq(String sessionId, String miracleType, Integer regionId, Long targetCivId) {}
    public record TriggerCrisisReq(String sessionId, String crisisType) {}
    public record RespondCrisisReq(String sessionId, String response) {}
    public record ColonyShipReq(String sessionId) {}
}
