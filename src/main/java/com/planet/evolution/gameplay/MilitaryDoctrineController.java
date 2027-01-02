package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 现代国防学说、兵役法、联合军演、军工出口与全球远征投送 HTTP API。 */
@RestController
@RequestMapping("/api/military")
public class MilitaryDoctrineController {

    private final MilitaryDoctrineService service;

    public MilitaryDoctrineController(MilitaryDoctrineService service) {
        this.service = service;
    }

    @GetMapping
    public MilitaryDoctrineService.MilitaryState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/doctrine")
    public MilitaryDoctrineService.ActionResult setDoctrine(@RequestBody(required = false) DoctrineRequest req) {
        if (req == null) return new MilitaryDoctrineService.ActionResult(false, "缺少国防学说参数", null);
        return service.setDoctrine(req.sessionId(), req.doctrine());
    }

    @PostMapping("/conscription")
    public MilitaryDoctrineService.ActionResult setConscription(@RequestBody(required = false) ConscriptionRequest req) {
        if (req == null) return new MilitaryDoctrineService.ActionResult(false, "缺少兵役制度参数", null);
        return service.setConscription(req.sessionId(), req.law());
    }

    @PostMapping("/exercise")
    public MilitaryDoctrineService.ActionResult conductExercise(@RequestBody(required = false) ExerciseRequest req) {
        if (req == null) return new MilitaryDoctrineService.ActionResult(false, "缺少军演类型参数", null);
        return service.conductExercise(req.sessionId(), req.kind());
    }

    @PostMapping("/arms-export")
    public MilitaryDoctrineService.ActionResult exportArms(@RequestBody(required = false) ArmsExportRequest req) {
        if (req == null) return new MilitaryDoctrineService.ActionResult(false, "缺少军工出口参数", null);
        return service.exportArms(req.sessionId(), req.targetCivId(), req.tier());
    }

    @PostMapping("/expedition")
    public MilitaryDoctrineService.ActionResult deployExpedition(@RequestBody(required = false) ExpeditionRequest req) {
        if (req == null) return new MilitaryDoctrineService.ActionResult(false, "缺少远征投送参数", null);
        return service.deployExpedition(req.sessionId(), req.kind(), req.targetCivId());
    }

    public record DoctrineRequest(String sessionId, String doctrine) {}
    public record ConscriptionRequest(String sessionId, String law) {}
    public record ExerciseRequest(String sessionId, String kind) {}
    public record ArmsExportRequest(String sessionId, Long targetCivId, String tier) {}
    public record ExpeditionRequest(String sessionId, String kind, Long targetCivId) {}
}
