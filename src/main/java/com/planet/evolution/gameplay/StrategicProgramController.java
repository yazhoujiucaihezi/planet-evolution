package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 国家预算分配、重大专项 / 五年计划与战略核威慑 HTTP API。 */
@RestController
@RequestMapping("/api/programs")
public class StrategicProgramController {

    private final StrategicProgramService service;

    public StrategicProgramController(StrategicProgramService service) {
        this.service = service;
    }

    @GetMapping
    public StrategicProgramService.ProgramState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/budget")
    public StrategicProgramService.ActionResult setBudget(@RequestBody(required = false) BudgetRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少预算参数", null);
        return service.setBudget(req.sessionId(), req.defense(), req.research(), req.welfare(),
                req.industry(), req.diplomacy());
    }

    @PostMapping("/budget/preset")
    public StrategicProgramService.ActionResult applyPreset(@RequestBody(required = false) PresetRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少预设参数", null);
        return service.applyPreset(req.sessionId(), req.preset());
    }

    @PostMapping("/launch")
    public StrategicProgramService.ActionResult launch(@RequestBody(required = false) LaunchRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少专项代码", null);
        return service.launchProgram(req.sessionId(), req.code());
    }

    @PostMapping("/custom-plan")
    public StrategicProgramService.ActionResult customPlan(@RequestBody(required = false) CustomPlanRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少五年计划参数", null);
        return service.launchCustomPlan(req.sessionId(), req.title(), req.focus(), req.durationYears());
    }

    @PostMapping("/rush")
    public StrategicProgramService.ActionResult rush(@RequestBody(required = false) RushRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少项目 ID", null);
        return service.rushProject(req.sessionId(), req.projectId());
    }

    @PostMapping("/nuclear/posture")
    public StrategicProgramService.ActionResult posture(@RequestBody(required = false) PostureRequest req) {
        if (req == null) return new StrategicProgramService.ActionResult(false, "缺少核姿态参数", null);
        return service.setNuclearPosture(req.sessionId(), req.posture());
    }

    @PostMapping("/nuclear/build")
    public StrategicProgramService.ActionResult build(@RequestBody(required = false) SessionRequest req) {
        return service.buildWarhead(req == null ? null : req.sessionId());
    }

    @PostMapping("/nuclear/test")
    public StrategicProgramService.ActionResult test(@RequestBody(required = false) SessionRequest req) {
        return service.nuclearTest(req == null ? null : req.sessionId());
    }

    @PostMapping("/nuclear/dismantle")
    public StrategicProgramService.ActionResult dismantle(@RequestBody(required = false) SessionRequest req) {
        return service.dismantleWarhead(req == null ? null : req.sessionId());
    }

    public record BudgetRequest(String sessionId, int defense, int research, int welfare, int industry, int diplomacy) {}
    public record PresetRequest(String sessionId, String preset) {}
    public record LaunchRequest(String sessionId, String code) {}
    public record CustomPlanRequest(String sessionId, String title, String focus, int durationYears) {}
    public record RushRequest(String sessionId, String projectId) {}
    public record PostureRequest(String sessionId, String posture) {}
    public record SessionRequest(String sessionId) {}
}
