package com.planet.evolution.gameplay;

import java.nio.charset.StandardCharsets;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Wave 4 REST 接口：时光机回放(#17)、帝国公报与通史导出(#18)、世界议会(#19)、LLM 观战竞技场(#20)。 */
@RestController
public class GameplayWave4Controller {

    private final ChronicleCouncilArenaService service;

    public GameplayWave4Controller(ChronicleCouncilArenaService service) {
        this.service = service;
    }

    // ==================== #17 时光机 ====================

    @GetMapping("/api/history/timeline")
    public ChronicleCouncilArenaService.TimelineState timeline() {
        return service.getTimeline();
    }

    // ==================== #18 帝国公报与通史导出 ====================

    @GetMapping("/api/chronicle/newspaper")
    public ChronicleCouncilArenaService.NewspaperState newspaper() {
        return service.getNewspaper();
    }

    @PostMapping("/api/chronicle/newspaper/generate")
    public ChronicleCouncilArenaService.NewspaperState generateNewspaper() {
        return service.generateNewspaper();
    }

    @GetMapping("/api/chronicle/export")
    public ResponseEntity<String> exportChronicle(@RequestParam(defaultValue = "md") String format) {
        boolean isHtml = "html".equalsIgnoreCase(format);
        String body = service.exportChronicle(isHtml ? "html" : "md");
        String filename = isHtml ? "planet-chronicle.html" : "planet-chronicle.md";
        MediaType mediaType = isHtml
                ? new MediaType("text", "html", StandardCharsets.UTF_8)
                : new MediaType("text", "markdown", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .body(body);
    }

    // ==================== #19 世界议会 ====================

    @GetMapping("/api/council")
    public ChronicleCouncilArenaService.CouncilState council(@RequestParam(required = false) String sessionId) {
        return service.getCouncil(sessionId);
    }

    @PostMapping("/api/council/propose")
    public ChronicleCouncilArenaService.CouncilResult propose(@RequestBody(required = false) ProposeReq req) {
        if (req == null) return new ChronicleCouncilArenaService.CouncilResult(false, null, "请求体不能为空");
        return service.proposeResolution(req.sessionId(), req.code(), req.targetCivId());
    }

    @PostMapping("/api/council/vote")
    public ChronicleCouncilArenaService.CouncilResult vote(@RequestBody(required = false) VoteReq req) {
        if (req == null) return new ChronicleCouncilArenaService.CouncilResult(false, null, "请求体不能为空");
        return service.voteResolution(req.sessionId(), req.resolutionId(), req.support());
    }

    @PostMapping("/api/council/lobby")
    public ChronicleCouncilArenaService.CouncilResult lobby(@RequestBody(required = false) LobbyReq req) {
        if (req == null) return new ChronicleCouncilArenaService.CouncilResult(false, null, "请求体不能为空");
        return service.lobbyVote(req.sessionId(), req.resolutionId(), req.targetCivId());
    }

    // ==================== #20 LLM 观战竞技场 ====================

    @GetMapping("/api/arena")
    public ChronicleCouncilArenaService.ArenaState arena() {
        return service.getArena();
    }

    @PostMapping("/api/arena/bind")
    public ChronicleCouncilArenaService.ArenaActionResult bind(@RequestBody(required = false) BindReq req) {
        if (req == null) return new ChronicleCouncilArenaService.ArenaActionResult(false, service.getArena(), "请求体不能为空");
        String provider = (req.provider() != null && !req.provider().isBlank()) ? req.provider() : req.providerId();
        return service.bindCivModel(req.civId(), provider, req.model());
    }

    @PostMapping("/api/arena/spectate")
    public ChronicleCouncilArenaService.ArenaActionResult spectate(@RequestBody(required = false) SpectateReq req) {
        return service.toggleSpectate(req == null ? null : req.enabled());
    }

    public record ProposeReq(String sessionId, String code, Long targetCivId) {}
    public record VoteReq(String sessionId, String resolutionId, boolean support) {}
    public record LobbyReq(String sessionId, String resolutionId, long targetCivId) {}
    public record BindReq(long civId, String provider, String providerId, String model) {}
    public record SpectateReq(Boolean enabled) {}
}
