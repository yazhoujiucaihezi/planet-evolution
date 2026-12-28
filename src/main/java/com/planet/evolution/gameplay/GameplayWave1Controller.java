package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Wave 1 玩法 REST 接口：谈判/条约/密约/日记/谍战 + 奇观/创教/自定义兵种。 */
@RestController
public class GameplayWave1Controller {

    private final DiplomacyIntrigueService intrigue;
    private final CreationForgeService forge;

    public GameplayWave1Controller(DiplomacyIntrigueService intrigue, CreationForgeService forge) {
        this.intrigue = intrigue;
        this.forge = forge;
    }

    // ==================== #1 #2 #3 外交阴谋 ====================

    @GetMapping("/api/intrigue/state")
    public DiplomacyIntrigueService.StateResult intrigueState(
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) Long targetCivId) {
        return intrigue.getState(sessionId, targetCivId);
    }

    @PostMapping("/api/intrigue/negotiate")
    public DiplomacyIntrigueService.NegotiateResult negotiate(@RequestBody NegotiateReq req) {
        return intrigue.negotiate(req.sessionId(), req.targetCivId(), req.message());
    }

    @PostMapping("/api/intrigue/treaty/sign")
    public DiplomacyIntrigueService.TreatySignResult signTreaty(@RequestBody SignTreatyReq req) {
        return intrigue.signTreaty(req.sessionId(), req.offerId());
    }

    @PostMapping("/api/intrigue/secret-pact")
    public DiplomacyIntrigueService.PactResult secretPact(@RequestBody SecretPactReq req) {
        return intrigue.formSecretPact(req.sessionId(), req.allyCivId(), req.victimCivId());
    }

    @GetMapping("/api/intrigue/diary/{civId}")
    public DiplomacyIntrigueService.DiaryResult diary(
            @PathVariable long civId,
            @RequestParam(required = false) String sessionId) {
        return intrigue.getDiary(sessionId, civId);
    }

    @PostMapping("/api/intrigue/espionage")
    public DiplomacyIntrigueService.EspionageResult espionage(@RequestBody EspionageReq req) {
        return intrigue.runEspionage(req.sessionId(), req.targetCivId(), req.missionType(), req.regionId(), req.thirdCivId());
    }

    // ==================== #4 #5 #6 造物工坊 ====================

    @GetMapping("/api/creations")
    public CreationForgeService.CreationsState creations(@RequestParam(required = false) String sessionId) {
        return forge.getCreations(sessionId);
    }

    @PostMapping("/api/creations/wonder")
    public CreationForgeService.ForgeWonderResult forgeWonder(@RequestBody WonderReq req) {
        return forge.forgeWonder(req.sessionId(), req.regionId(), req.name(), req.description());
    }

    @PostMapping("/api/creations/doctrine")
    public CreationForgeService.ForgeDoctrineResult forgeDoctrine(@RequestBody DoctrineReq req) {
        return forge.forgeDoctrine(req.sessionId(), req.kind(), req.name(), req.tenet());
    }

    @PostMapping("/api/creations/unit")
    public CreationForgeService.ForgeUnitResult forgeUnit(@RequestBody UnitReq req) {
        return forge.forgeUnit(req.sessionId(), req.name(), req.concept());
    }

    public record NegotiateReq(String sessionId, long targetCivId, String message) {}
    public record SignTreatyReq(String sessionId, String offerId) {}
    public record SecretPactReq(String sessionId, long allyCivId, long victimCivId) {}
    public record EspionageReq(String sessionId, long targetCivId, String missionType, Integer regionId, Long thirdCivId) {}
    public record WonderReq(String sessionId, Integer regionId, String name, String description) {}
    public record DoctrineReq(String sessionId, String kind, String name, String tenet) {}
    public record UnitReq(String sessionId, String name, String concept) {}
}
