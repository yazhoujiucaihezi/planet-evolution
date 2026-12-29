package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Wave 2 玩法 REST 接口：朝堂内阁(#8)、活人伟人(#9)、商路与资源(#11)、气候与超级工程(#12)、多回合战争(#13)。 */
@RestController
public class GameplayWave2Controller {

    private final CourtHeroService courtHero;
    private final TradeGeoWarService tradeGeoWar;

    public GameplayWave2Controller(CourtHeroService courtHero, TradeGeoWarService tradeGeoWar) {
        this.courtHero = courtHero;
        this.tradeGeoWar = tradeGeoWar;
    }

    // ==================== #8 朝堂内阁 ====================

    @GetMapping("/api/court")
    public CourtHeroService.CourtState court(@RequestParam(required = false) String sessionId) {
        return courtHero.getCourt(sessionId);
    }

    @PostMapping("/api/court/regime")
    public CourtHeroService.RegimeResult setRegime(@RequestBody(required = false) RegimeReq req) {
        if (req == null) return new CourtHeroService.RegimeResult(false, "", "请求体不能为空");
        return courtHero.setRegime(req.sessionId(), req.regime());
    }

    @PostMapping("/api/court/proposal/adopt")
    public CourtHeroService.AdoptResult adoptProposal(@RequestBody(required = false) AdoptReq req) {
        if (req == null) return new CourtHeroService.AdoptResult(false, false, "请求体不能为空", null, java.util.List.of());
        return courtHero.adoptProposal(req.sessionId(), req.proposalId());
    }

    // ==================== #9 活人伟人 ====================

    @GetMapping("/api/heroes")
    public CourtHeroService.HeroesState heroes(@RequestParam(required = false) String sessionId) {
        return courtHero.getHeroes(sessionId);
    }

    @PostMapping("/api/heroes/recruit")
    public CourtHeroService.RecruitResult recruitHero(@RequestBody(required = false) RecruitReq req) {
        if (req == null) return new CourtHeroService.RecruitResult(false, null, "请求体不能为空");
        return courtHero.recruitHero(req.sessionId(), req.role());
    }

    @PostMapping("/api/heroes/{id}/assign")
    public CourtHeroService.AssignResult assignHero(@PathVariable String id, @RequestBody(required = false) AssignHeroReq req) {
        if (req == null) return new CourtHeroService.AssignResult(false, null, "请求体不能为空");
        return courtHero.assignHero(req.sessionId(), id, req.regionId(), req.targetCivId());
    }

    // ==================== #11 丝绸之路商路 ====================

    @GetMapping("/api/trade/routes")
    public TradeGeoWarService.RoutesState tradeRoutes(@RequestParam(required = false) String sessionId) {
        return tradeGeoWar.getRoutes(sessionId);
    }

    @PostMapping("/api/trade/route")
    public TradeGeoWarService.RouteActionResult createRoute(@RequestBody(required = false) RouteReq req) {
        if (req == null) return new TradeGeoWarService.RouteActionResult(false, null, "请求体不能为空");
        return tradeGeoWar.createRoute(req.sessionId(), req.fromRegionId(), req.toRegionId());
    }

    @DeleteMapping("/api/trade/route/{id}")
    public TradeGeoWarService.RouteActionResult deleteRoute(
            @PathVariable String id,
            @RequestParam(required = false) String sessionId) {
        return tradeGeoWar.deleteRoute(sessionId, id);
    }

    @PostMapping("/api/trade/raid")
    public TradeGeoWarService.RouteActionResult raidRoute(@RequestBody(required = false) RaidReq req) {
        if (req == null) return new TradeGeoWarService.RouteActionResult(false, null, "请求体不能为空");
        return tradeGeoWar.raidRoute(req.sessionId(), req.routeId());
    }

    // ==================== #12 气候与超级工程 ====================

    @GetMapping("/api/geo/state")
    public TradeGeoWarService.GeoState geoState() {
        return tradeGeoWar.getGeoState();
    }

    @PostMapping("/api/geo/project")
    public TradeGeoWarService.ProjectResult buildProject(@RequestBody(required = false) ProjectReq req) {
        if (req == null) return new TradeGeoWarService.ProjectResult(false, null, "请求体不能为空");
        return tradeGeoWar.buildProject(req.sessionId(), req.projectType(), req.regionId(), req.targetRegionId());
    }

    // ==================== #13 多回合围城战役 ====================

    @GetMapping("/api/war/campaigns")
    public TradeGeoWarService.CampaignsState campaigns(@RequestParam(required = false) String sessionId) {
        return tradeGeoWar.getCampaigns(sessionId);
    }

    @PostMapping("/api/war/campaign")
    public TradeGeoWarService.CampaignActionResult launchCampaign(@RequestBody(required = false) CampaignReq req) {
        if (req == null) return new TradeGeoWarService.CampaignActionResult(false, null, "请求体不能为空");
        return tradeGeoWar.launchCampaign(req.sessionId(), req.fromRegionId(), req.targetRegionId());
    }

    @PostMapping("/api/war/campaign/{id}/action")
    public TradeGeoWarService.CampaignActionResult campaignAction(
            @PathVariable String id,
            @RequestBody(required = false) CampaignActReq req) {
        if (req == null) return new TradeGeoWarService.CampaignActionResult(false, null, "请求体不能为空");
        return tradeGeoWar.campaignAction(req.sessionId(), id, req.action());
    }

    public record RegimeReq(String sessionId, String regime) {}
    public record AdoptReq(String sessionId, String proposalId) {}
    public record RecruitReq(String sessionId, String role) {}
    public record AssignHeroReq(String sessionId, Integer regionId, Long targetCivId) {}
    public record RouteReq(String sessionId, int fromRegionId, int toRegionId) {}
    public record RaidReq(String sessionId, String routeId) {}
    public record ProjectReq(String sessionId, String projectType, int regionId, Integer targetRegionId) {}
    public record CampaignReq(String sessionId, int fromRegionId, int targetRegionId) {}
    public record CampaignActReq(String sessionId, String action) {}
}
