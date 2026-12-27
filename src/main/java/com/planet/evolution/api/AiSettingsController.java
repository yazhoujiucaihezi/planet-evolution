package com.planet.evolution.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.service.AiConfigService;

/** AI 供应商配置与连通性测试接口（所有响应严格脱敏 API Key）。 */
@RestController
@RequestMapping("/api/ai")
public class AiSettingsController {

    private final AiConfigService configService;
    private final AiNarrator aiNarrator;

    public AiSettingsController(AiConfigService configService, AiNarrator aiNarrator) {
        this.configService = configService;
        this.aiNarrator = aiNarrator;
    }

    @GetMapping("/settings")
    public AiConfigService.AiSettingsView getSettings() {
        return configService.getSettingsView();
    }

    @PostMapping("/settings")
    public SaveSettingsResponse saveSettings(@RequestBody(required = false) AiConfigService.UpdateRequest request) {
        AiConfigService.AiSettingsView updated = configService.update(request);
        return new SaveSettingsResponse(true, updated);
    }

    @PostMapping("/test")
    public AiNarrator.TestResult testConnection(@RequestBody(required = false) AiConfigService.UpdateRequest override) {
        AiConfigService.AiRuntimeConfig effective = configService.resolveWithOverrides(override);
        return aiNarrator.testConnection(effective);
    }

    public record SaveSettingsResponse(boolean ok, AiConfigService.AiSettingsView settings) {
    }
}
