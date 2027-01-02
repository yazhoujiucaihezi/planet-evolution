package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 多边国际集团、隐秘情报暗战与导演沙盒 REST API。 */
@RestController
@RequestMapping("/api/bloc-intel")
public class BlocAndIntelController {

    private final BlocAndIntelService service;

    public BlocAndIntelController(BlocAndIntelService service) {
        this.service = service;
    }

    public record CreateBlocReq(String sessionId, String name, String type) {}
    public record MemberReq(String sessionId, long targetCivId) {}
    public record SessionReq(String sessionId) {}
    public record CovertReq(String sessionId, String opType, long targetCivId) {}
    public record SpawnNationReq(String sessionId, String name, Integer regionId, Integer techLevel, Integer startingPoints) {}
    public record TransferRegionReq(String sessionId, int regionId, long newOwnerCivId) {}
    public record TriggerEventReq(String sessionId, String category) {}
    public record ClimateReq(String sessionId, Double carbonDelta, Double tempDelta) {}
    public record GrantReq(String sessionId, Long targetCivId, Integer amount) {}

    @GetMapping
    public BlocAndIntelService.BlocIntelState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/bloc/create")
    public BlocAndIntelService.ActionResult createBloc(@RequestBody(required = false) CreateBlocReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.createBloc(req.sessionId(), req.name(), req.type());
    }

    @PostMapping("/bloc/invite")
    public BlocAndIntelService.ActionResult inviteToBloc(@RequestBody(required = false) MemberReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.inviteToBloc(req.sessionId(), req.targetCivId());
    }

    @PostMapping("/bloc/exercise")
    public BlocAndIntelService.ActionResult jointExercise(@RequestBody(required = false) SessionReq req) {
        return service.jointExercise(req == null ? null : req.sessionId());
    }

    @PostMapping("/bloc/expel")
    public BlocAndIntelService.ActionResult expelMember(@RequestBody(required = false) MemberReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.expelMember(req.sessionId(), req.targetCivId());
    }

    @PostMapping("/bloc/leave")
    public BlocAndIntelService.ActionResult leaveBloc(@RequestBody(required = false) SessionReq req) {
        return service.leaveOrDisbandBloc(req == null ? null : req.sessionId());
    }

    @PostMapping("/covert")
    public BlocAndIntelService.ActionResult covertOp(@RequestBody(required = false) CovertReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.covertOp(req.sessionId(), req.opType(), req.targetCivId());
    }

    @PostMapping("/sandbox/spawn-nation")
    public BlocAndIntelService.ActionResult spawnNation(@RequestBody(required = false) SpawnNationReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.sandboxSpawnNation(req.sessionId(), req.name(), req.regionId(), req.techLevel(), req.startingPoints());
    }

    @PostMapping("/sandbox/transfer-region")
    public BlocAndIntelService.ActionResult transferRegion(@RequestBody(required = false) TransferRegionReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.sandboxTransferRegion(req.sessionId(), req.regionId(), req.newOwnerCivId());
    }

    @PostMapping("/sandbox/trigger-event")
    public BlocAndIntelService.ActionResult triggerEvent(@RequestBody(required = false) TriggerEventReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.sandboxTriggerEvent(req.sessionId(), req.category());
    }

    @PostMapping("/sandbox/climate")
    public BlocAndIntelService.ActionResult adjustClimate(@RequestBody(required = false) ClimateReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.sandboxAdjustClimate(req.sessionId(), req.carbonDelta(), req.tempDelta());
    }

    @PostMapping("/sandbox/grant")
    public BlocAndIntelService.ActionResult grantAid(@RequestBody(required = false) GrantReq req) {
        if (req == null) return new BlocAndIntelService.ActionResult(false, "请求体不能为空", null);
        return service.sandboxGrantAid(req.sessionId(), req.targetCivId(), req.amount());
    }
}
