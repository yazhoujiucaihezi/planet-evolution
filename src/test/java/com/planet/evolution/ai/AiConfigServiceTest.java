package com.planet.evolution.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.service.AiConfigService;

class AiConfigServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void persistenceRoundTripMaskingPreserveAndClearKey() {
        Path cfgFile = tempDir.resolve("ai-config.local.json");
        ObjectMapper mapper = new ObjectMapper();
        AiConfigService service = new AiConfigService(cfgFile, k -> null, mapper);

        // Save DeepSeek config with real secret key
        AiConfigService.AiSettingsView saved = service.update(new AiConfigService.UpdateRequest(
                "deepseek", "https://api.deepseek.com/v1/", "deepseek-chat", "deepseek-reasoner",
                "sk-secret1234567890", false, 30));

        assertEquals("deepseek", saved.provider());
        assertEquals("https://api.deepseek.com/v1", saved.baseUrl());
        assertTrue(saved.hasApiKey());
        assertEquals("sk-***7890", saved.apiKeyMasked());
        assertEquals(30, saved.timeoutSeconds());
        assertEquals(6, saved.providers().size());

        // Reload from disk -> key persisted intact
        AiConfigService reloaded = new AiConfigService(cfgFile, k -> null, mapper);
        assertEquals("sk-secret1234567890", reloaded.getRuntimeConfig().apiKey());
        assertEquals("sk-***7890", reloaded.getSettingsView().apiKeyMasked());

        // Blank key update preserves existing secret
        reloaded.update(new AiConfigService.UpdateRequest(
                "deepseek", null, null, null, "   ", false, 20));
        assertEquals("sk-secret1234567890", reloaded.getRuntimeConfig().apiKey());
        assertEquals(20, reloaded.getRuntimeConfig().timeoutSeconds());

        // Masked key echoed back preserves existing secret
        reloaded.update(new AiConfigService.UpdateRequest(
                "deepseek", null, null, null, "sk-***7890", false, null));
        assertEquals("sk-secret1234567890", reloaded.getRuntimeConfig().apiKey());

        // clearApiKey=true wipes stored secret
        AiConfigService.AiSettingsView cleared = reloaded.update(new AiConfigService.UpdateRequest(
                "deepseek", null, null, null, null, true, null));
        assertFalse(cleared.hasApiKey());
        assertEquals("", cleared.apiKeyMasked());
        assertEquals("", reloaded.getRuntimeConfig().apiKey());
    }

    @Test
    void envFallbackWorksWhenNoLocalFileExists() {
        Path missing = tempDir.resolve("does-not-exist.json");
        Map<String, String> env = Map.of(
                "DEEPSEEK_API_KEY", "sk-envkey9999",
                "AI_MODEL", "custom-model");
        AiConfigService service = new AiConfigService(missing, env::get, new ObjectMapper());

        assertEquals("deepseek", service.getRuntimeConfig().provider());
        assertEquals("sk-envkey9999", service.getRuntimeConfig().apiKey());
        assertEquals("custom-model", service.getRuntimeConfig().fastModel());
        assertEquals("custom-model", service.getRuntimeConfig().smartModel());
        assertEquals("sk-***9999", service.getSettingsView().apiKeyMasked());
    }

    @Test
    void geminiEnvFallbackWorksWhenNoLocalFileExists() {
        Path missing = tempDir.resolve("does-not-exist-gemini.json");
        Map<String, String> env = Map.of("GEMINI_API_KEY", "AIzaTestKey1234");
        AiConfigService service = new AiConfigService(missing, env::get, new ObjectMapper());

        assertEquals("gemini", service.getRuntimeConfig().provider());
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", service.getRuntimeConfig().baseUrl());
        assertEquals("gemini-3.5-flash-lite", service.getRuntimeConfig().fastModel());
        assertEquals("gemini-3.5-flash", service.getRuntimeConfig().smartModel());
        assertEquals("AIzaTestKey1234", service.getRuntimeConfig().apiKey());
    }
}
