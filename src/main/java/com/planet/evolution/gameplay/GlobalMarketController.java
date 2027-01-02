package com.planet.evolution.gameplay;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 全球战略大宗商品交易所与自由双边条约起草室 REST API。 */
@RestController
@RequestMapping("/api/market")
public class GlobalMarketController {

    private final GlobalMarketService service;

    public GlobalMarketController(GlobalMarketService service) {
        this.service = service;
    }

    public record TradeReq(String sessionId, String commodity, String side, int quantity) {}
    public record ConsumeReq(String sessionId, String commodity, int units) {}
    public record CartelReq(String sessionId, String commodity) {}
    public record EmbargoReq(String sessionId, long targetCivId, String commodity) {}

    @GetMapping
    public GlobalMarketService.MarketState getState(@RequestParam(required = false) String sessionId) {
        return service.getState(sessionId);
    }

    @PostMapping("/trade")
    public GlobalMarketService.ActionResult trade(@RequestBody(required = false) TradeReq req) {
        if (req == null) return new GlobalMarketService.ActionResult(false, "请求体不能为空", null);
        return service.tradeCommodity(req.sessionId(), req.commodity(), req.side(), req.quantity());
    }

    @PostMapping("/consume")
    public GlobalMarketService.ActionResult consume(@RequestBody(required = false) ConsumeReq req) {
        if (req == null) return new GlobalMarketService.ActionResult(false, "请求体不能为空", null);
        return service.consumeStockpile(req.sessionId(), req.commodity(), req.units());
    }

    @PostMapping("/cartel")
    public GlobalMarketService.ActionResult cartel(@RequestBody(required = false) CartelReq req) {
        if (req == null) return new GlobalMarketService.ActionResult(false, "请求体不能为空", null);
        return service.cartelCut(req.sessionId(), req.commodity());
    }

    @PostMapping("/embargo")
    public GlobalMarketService.ActionResult embargo(@RequestBody(required = false) EmbargoReq req) {
        if (req == null) return new GlobalMarketService.ActionResult(false, "请求体不能为空", null);
        return service.embargoCommodity(req.sessionId(), req.targetCivId(), req.commodity());
    }

    @PostMapping("/treaty/evaluate")
    public GlobalMarketService.TreatyEvaluation evaluate(@RequestBody(required = false) GlobalMarketService.TreatyDraft req) {
        return service.evaluateTreaty(req);
    }

    @PostMapping("/treaty/sign")
    public GlobalMarketService.TreatySignResult sign(@RequestBody(required = false) GlobalMarketService.TreatyDraft req) {
        return service.signTreaty(req);
    }
}
