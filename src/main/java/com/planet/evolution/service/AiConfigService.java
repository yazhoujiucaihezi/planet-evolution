package com.planet.evolution.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 多供应商 AI 配置管理：
 * <ul>
 *   <li>内置 6 个 OpenAI 兼容预设（Google Gemini / DeepSeek / MiniMax / SiliconFlow / OpenAI / Ollama）；</li>
 *   <li>持久化到本地 gitignored {@code ai-config.local.json}；</li>
 *   <li>无本地文件时回退读取环境变量；</li>
 *   <li>所有对外视图与日志严格脱敏 API Key，空白或脱敏回传绝不覆盖已有密钥。</li>
 * </ul>
 */
@Service
public class AiConfigService {

    private static final Logger log = LoggerFactory.getLogger(AiConfigService.class);
    public static final int DEFAULT_TIMEOUT_SECONDS = 25;
    public static final Path DEFAULT_CONFIG_PATH = Path.of("ai-config.local.json");

    public static final List<ProviderPreset> PRESETS = List.of(
            new ProviderPreset("gemini", "Google Gemini",
                    "https://generativelanguage.googleapis.com/v1beta/openai",
                    "gemini-3.5-flash-lite", "gemini-3.5-flash", true),
            new ProviderPreset("deepseek", "DeepSeek",
                    "https://api.deepseek.com/v1", "deepseek-chat", "deepseek-reasoner", true),
            new ProviderPreset("minimax", "MiniMax",
                    "https://api.minimax.chat/v1", "MiniMax-M2.5", "MiniMax-M2.5", true),
            new ProviderPreset("siliconflow", "SiliconFlow",
                    "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct", "Qwen/Qwen2.5-72B-Instruct", true),
            new ProviderPreset("openai", "OpenAI / Compatible",
                    "https://api.openai.com/v1", "gpt-4o-mini", "gpt-4o", true),
            new ProviderPreset("ollama", "Ollama (Local)",
                    "http://127.0.0.1:11434/v1", "qwen2.5:7b", "qwen2.5:14b", false));

    private static final Map<String, ProviderPreset> PRESET_BY_ID;

    static {
        java.util.LinkedHashMap<String, ProviderPreset> map = new java.util.LinkedHashMap<>();
        for (ProviderPreset preset : PRESETS) {
            map.put(preset.id(), preset);
        }
        PRESET_BY_ID = Map.copyOf(map);
    }

    public record ProviderPreset(
            String id,
            String label,
            String defaultBaseUrl,
            String defaultFastModel,
            String defaultSmartModel,
            boolean requiresKey) {
    }

    public record AiRuntimeConfig(
            String provider,
            String baseUrl,
            String fastModel,
            String smartModel,
            String apiKey,
            int timeoutSeconds) {
    }

    public record AiSettingsView(
            String provider,
            String baseUrl,
            String fastModel,
            String smartModel,
            String apiKeyMasked,
            boolean hasApiKey,
            int timeoutSeconds,
            List<ProviderPreset> providers) {
    }

    public record UpdateRequest(
            String provider,
            String baseUrl,
            String fastModel,
            String smartModel,
            String apiKey,
            Boolean clearApiKey,
            Integer timeoutSeconds) {
    }

    private final Path configPath;
    private final Function<String, String> envLookup;
    private final ObjectMapper objectMapper;
    private volatile AiRuntimeConfig current;

    @Autowired
    public AiConfigService(ObjectMapper objectMapper) {
        this(DEFAULT_CONFIG_PATH, System::getenv, objectMapper);
    }

    public AiConfigService(Path configPath, Function<String, String> envLookup, ObjectMapper objectMapper) {
        this.configPath = configPath == null ? DEFAULT_CONFIG_PATH : configPath;
        this.envLookup = envLookup == null ? k -> null : envLookup;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.current = loadInitialConfig();
    }

    public AiRuntimeConfig getRuntimeConfig() {
        return current;
    }

    public AiSettingsView getSettingsView() {
        return toView(current);
    }

    public synchronized AiSettingsView update(UpdateRequest request) {
        if (request == null) {
            return toView(current);
        }
        AiRuntimeConfig base = current;
        String provider = normalizeProvider(request.provider() != null ? request.provider() : base.provider());
        ProviderPreset preset = PRESET_BY_ID.get(provider);

        String baseUrl = hasText(request.baseUrl())
                ? trimTrailingSlash(request.baseUrl())
                : (provider.equals(base.provider()) && hasText(base.baseUrl())
                        ? base.baseUrl() : preset.defaultBaseUrl());
        String fastModel = hasText(request.fastModel())
                ? request.fastModel().trim()
                : (provider.equals(base.provider()) && hasText(base.fastModel())
                        ? base.fastModel() : preset.defaultFastModel());
        String smartModel = hasText(request.smartModel())
                ? request.smartModel().trim()
                : (provider.equals(base.provider()) && hasText(base.smartModel())
                        ? base.smartModel() : preset.defaultSmartModel());

        String apiKey = base.apiKey();
        boolean switchingProvider = !provider.equals(base.provider());
        if (Boolean.TRUE.equals(request.clearApiKey())) {
            apiKey = "";
        } else if (hasText(request.apiKey()) && !request.apiKey().contains("***")) {
            apiKey = request.apiKey().trim();
        } else if (switchingProvider) {
            apiKey = "ollama".equals(provider) ? "ollama" : "";
        }

        int timeout = request.timeoutSeconds() == null
                ? base.timeoutSeconds()
                : clampTimeout(request.timeoutSeconds());

        AiRuntimeConfig updated = new AiRuntimeConfig(provider, baseUrl, fastModel, smartModel, apiKey, timeout);
        saveToDisk(updated);
        this.current = updated;
        log.info("AI 配置已更新：provider={}, fastModel={}, smartModel={}, hasKey={}, timeout={}s",
                provider, fastModel, smartModel, hasText(apiKey), timeout);
        return toView(updated);
    }

    /** 合并测试探测时传入的临时覆盖参数（未传或脱敏的字段沿用已保存配置）。 */
    public AiRuntimeConfig resolveWithOverrides(UpdateRequest override) {
        AiRuntimeConfig base = current;
        if (override == null) {
            return base;
        }
        String provider = hasText(override.provider()) ? normalizeProvider(override.provider()) : base.provider();
        ProviderPreset preset = PRESET_BY_ID.get(provider);
        String baseUrl = hasText(override.baseUrl())
                ? trimTrailingSlash(override.baseUrl())
                : (provider.equals(base.provider()) ? base.baseUrl() : preset.defaultBaseUrl());
        String fastModel = hasText(override.fastModel())
                ? override.fastModel().trim()
                : (provider.equals(base.provider()) ? base.fastModel() : preset.defaultFastModel());
        String smartModel = hasText(override.smartModel())
                ? override.smartModel().trim()
                : (provider.equals(base.provider()) ? base.smartModel() : preset.defaultSmartModel());
        String apiKey = (hasText(override.apiKey()) && !override.apiKey().contains("***"))
                ? override.apiKey().trim()
                : (Boolean.TRUE.equals(override.clearApiKey()) ? ""
                        : (provider.equals(base.provider()) ? base.apiKey() : ("ollama".equals(provider) ? "ollama" : "")));
        int timeout = override.timeoutSeconds() == null
                ? base.timeoutSeconds()
                : clampTimeout(override.timeoutSeconds());
        return new AiRuntimeConfig(provider, baseUrl, fastModel, smartModel, apiKey, timeout);
    }

    public static String maskKey(String key) {
        if (!hasText(key)) {
            return "";
        }
        String trimmed = key.trim();
        if (trimmed.length() <= 8) {
            return "***";
        }
        return trimmed.substring(0, 3) + "***" + trimmed.substring(trimmed.length() - 4);
    }

    public static ProviderPreset presetOf(String providerId) {
        return PRESET_BY_ID.getOrDefault(normalizeProvider(providerId), PRESET_BY_ID.get("siliconflow"));
    }

    private AiRuntimeConfig loadInitialConfig() {
        if (Files.isRegularFile(configPath)) {
            try {
                AiRuntimeConfig loaded = objectMapper.readValue(configPath.toFile(), AiRuntimeConfig.class);
                String provider = normalizeProvider(loaded.provider());
                ProviderPreset preset = PRESET_BY_ID.get(provider);
                String loadedKey = loaded.apiKey() == null ? "" : loaded.apiKey().trim();
                if (!hasText(loadedKey) && preset.requiresKey()) {
                    String envKey = envKeyFor(provider);
                    if (hasText(envKey)) {
                        loadedKey = envKey.trim();
                    }
                }
                return new AiRuntimeConfig(
                        provider,
                        hasText(loaded.baseUrl()) ? trimTrailingSlash(loaded.baseUrl()) : preset.defaultBaseUrl(),
                        hasText(loaded.fastModel()) ? loaded.fastModel().trim() : preset.defaultFastModel(),
                        hasText(loaded.smartModel()) ? loaded.smartModel().trim() : preset.defaultSmartModel(),
                        loadedKey,
                        loaded.timeoutSeconds() > 0 ? clampTimeout(loaded.timeoutSeconds()) : DEFAULT_TIMEOUT_SECONDS);
            } catch (Exception e) {
                log.warn("读取本地 AI 配置 {} 失败，将回退环境变量：{}", configPath, e.getMessage());
            }
        }
        return loadFromEnv();
    }

    private AiRuntimeConfig loadFromEnv() {
        String provider = normalizeProvider(env("AI_PROVIDER"));
        if (!hasText(env("AI_PROVIDER"))) {
            if (hasText(env("GEMINI_API_KEY")) || hasText(env("GOOGLE_API_KEY"))) {
                provider = "gemini";
            } else if (hasText(env("DEEPSEEK_API_KEY"))) {
                provider = "deepseek";
            } else if (hasText(env("MINIMAX_API_KEY"))) {
                provider = "minimax";
            } else if (hasText(env("SILICONFLOW_API_KEY"))) {
                provider = "siliconflow";
            } else if (hasText(env("OPENAI_API_KEY"))) {
                provider = "openai";
            } else {
                provider = "siliconflow";
            }
        }
        ProviderPreset preset = PRESET_BY_ID.get(provider);
        String apiKey = envKeyFor(provider);
        String baseUrl = hasText(env("AI_BASE_URL")) ? trimTrailingSlash(env("AI_BASE_URL")) : preset.defaultBaseUrl();
        String envModel = env("AI_MODEL");
        String envFast = env("AI_FAST_MODEL");
        String envSmart = env("AI_SMART_MODEL");
        String fastModel = hasText(envFast) ? envFast.trim()
                : (hasText(envModel) ? envModel.trim() : preset.defaultFastModel());
        String smartModel = hasText(envSmart) ? envSmart.trim()
                : (hasText(envModel) ? envModel.trim() : preset.defaultSmartModel());
        return new AiRuntimeConfig(provider, baseUrl, fastModel, smartModel, apiKey == null ? "" : apiKey.trim(),
                DEFAULT_TIMEOUT_SECONDS);
    }

    private String envKeyFor(String provider) {
        return switch (provider) {
            case "gemini" -> firstNonBlank(env("GEMINI_API_KEY"),
                    firstNonBlank(env("GOOGLE_API_KEY"), env("AI_API_KEY")));
            case "deepseek" -> firstNonBlank(env("DEEPSEEK_API_KEY"), env("AI_API_KEY"));
            case "minimax" -> firstNonBlank(env("MINIMAX_API_KEY"), env("AI_API_KEY"));
            case "siliconflow" -> firstNonBlank(env("SILICONFLOW_API_KEY"), env("AI_API_KEY"));
            case "openai" -> firstNonBlank(env("OPENAI_API_KEY"), env("AI_API_KEY"));
            case "ollama" -> firstNonBlank(env("AI_API_KEY"), "ollama");
            default -> "";
        };
    }

    private void saveToDisk(AiRuntimeConfig cfg) {
        try {
            Path parent = configPath.toAbsolutePath().getParent();
            if (parent != null && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            Path tmp = configPath.resolveSibling(configPath.getFileName().toString() + ".tmp");
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), cfg);
            try {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.error("写入本地 AI 配置 {} 失败：{}", configPath, e.getMessage());
        }
    }

    private AiSettingsView toView(AiRuntimeConfig cfg) {
        boolean hasKey = hasText(cfg.apiKey()) && !"ollama".equals(cfg.provider());
        return new AiSettingsView(
                cfg.provider(),
                cfg.baseUrl(),
                cfg.fastModel(),
                cfg.smartModel(),
                hasKey ? maskKey(cfg.apiKey()) : "",
                hasKey,
                cfg.timeoutSeconds(),
                PRESETS);
    }

    private String env(String name) {
        return envLookup.apply(name);
    }

    private static String normalizeProvider(String raw) {
        if (!hasText(raw)) {
            return "siliconflow";
        }
        String lower = raw.trim().toLowerCase();
        return PRESET_BY_ID.containsKey(lower) ? lower : "siliconflow";
    }

    private static String trimTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static int clampTimeout(int seconds) {
        return Math.max(3, Math.min(120, seconds));
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String firstNonBlank(String a, String b) {
        if (hasText(a)) {
            return a.trim();
        }
        return hasText(b) ? b.trim() : "";
    }
}
