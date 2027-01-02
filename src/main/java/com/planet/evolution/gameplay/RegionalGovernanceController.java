package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 行省特区、地方税率与自定义行省改名 HTTP API。 */
@RestController
@RequestMapping("/api/regions-gov")
public class RegionalGovernanceController {

    private final RegionalGovernanceService service;

    public RegionalGovernanceController(RegionalGovernanceService service) {
        this.service = service;
    }

    @GetMapping
    public RegionalGovernanceService.RegionalOverview overview(@RequestParam(required = false) String sessionId) {
        return service.getOverview(sessionId);
    }

    @GetMapping("/{regionId}")
    public RegionalGovernanceService.RegionGovernanceView getRegion(@PathVariable int regionId,
            @RequestParam(required = false) String sessionId) {
        return service.getRegionView(sessionId, regionId);
    }

    @PostMapping("/{regionId}/zone")
    public RegionalGovernanceService.ActionResult setZone(@PathVariable int regionId,
            @RequestBody(required = false) ZoneRequest req) {
        if (req == null) return new RegionalGovernanceService.ActionResult(false, "缺少特区参数", null, null);
        return service.setZone(req.sessionId(), regionId, req.zone());
    }

    @PostMapping("/{regionId}/tax")
    public RegionalGovernanceService.ActionResult setTax(@PathVariable int regionId,
            @RequestBody(required = false) TaxRequest req) {
        if (req == null) return new RegionalGovernanceService.ActionResult(false, "缺少税率参数", null, null);
        return service.setTax(req.sessionId(), regionId, req.tax());
    }

    @PostMapping("/{regionId}/rename")
    public RegionalGovernanceService.ActionResult rename(@PathVariable int regionId,
            @RequestBody(required = false) RenameRequest req) {
        if (req == null) return new RegionalGovernanceService.ActionResult(false, "缺少新名称", null, null);
        return service.renameRegion(req.sessionId(), regionId, req.name());
    }

    public record ZoneRequest(String sessionId, String zone) {}
    public record TaxRequest(String sessionId, String tax) {}
    public record RenameRequest(String sessionId, String name) {}
}
