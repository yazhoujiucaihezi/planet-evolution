package com.planet.evolution.ai;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.service.AiConfigService;

/**
 * 多供应商 OpenAI 兼容 LLM 调用器：
 * <ul>
 *   <li>支持 Fast（背景编年史/摘要）与 Smart（玩家指令/战略决策）双模型路由；</li>
 *   <li>显式连接超时（5s）与读取超时（默认 25s，可配置）；</li>
 *   <li>分离 {@code system} 与 {@code user} 消息（利好 Prompt Cache），可选 {@code json_object} 并自动降级；</li>
 *   <li>HTTP 429 / 5xx / 瞬时 IO 指数退避重试（最多 2 次），全流程 SLF4J 日志且不泄露密钥。</li>
 * </ul>
 */
@Component
public class AiNarrator {

    private static final Logger log = LoggerFactory.getLogger(AiNarrator.class);
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    private static final int MAX_RETRIES = 2;
    private static final long DEFAULT_INITIAL_BACKOFF_MS = 250L;
    private static final int TEST_TIMEOUT_SECONDS = 8;

    public enum ModelTier {
        FAST,
        SMART
    }

    public record TestResult(boolean ok, long latencyMs, String model, String message) {
    }

    private final AiConfigService configService;
    private volatile int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
    private volatile long initialBackoffMs = DEFAULT_INITIAL_BACKOFF_MS;
    private volatile int overrideReadTimeoutMs = -1;

    /** 兼容独立探针 / 离线脚本的无参构造。 */
    public AiNarrator() {
        this(new AiConfigService(new ObjectMapper()));
    }

    @Autowired
    public AiNarrator(AiConfigService configService) {
        this.configService = configService;
    }

    /** 测试专用：覆盖超时与退避参数以加快单元测试。 */
    public void configureForTest(int connectTimeoutMs, int readTimeoutMs, long initialBackoffMs) {
        this.connectTimeoutMs = Math.max(50, connectTimeoutMs);
        this.overrideReadTimeoutMs = Math.max(50, readTimeoutMs);
        this.initialBackoffMs = Math.max(0L, initialBackoffMs);
    }

    /** 兼容旧调用：默认走 FAST 档位纯文本。 */
    public String narrate(String eventSummary) {
        return narrate(null, eventSummary, ModelTier.FAST, false);
    }

    /** 完整双模型路由调用：分离 system/user 消息、可选 JSON 模式与自动重试/降级。 */
    public String narrate(String systemPrompt, String userPrompt, ModelTier tier, boolean jsonMode) {
        AiConfigService.AiRuntimeConfig cfg = configService.getRuntimeConfig();
        if (cfg == null || userPrompt == null || userPrompt.isBlank()) {
            return null;
        }
        AiConfigService.ProviderPreset preset = AiConfigService.presetOf(cfg.provider());
        boolean hasKey = cfg.apiKey() != null && !cfg.apiKey().isBlank();
        if (preset.requiresKey() && !hasKey) {
            log.debug("AI 供应商 {} 未配置 API Key，跳过调用", cfg.provider());
            return null;
        }
        String model = tier == ModelTier.SMART ? cfg.smartModel() : cfg.fastModel();
        int readTimeoutMs = overrideReadTimeoutMs > 0
                ? overrideReadTimeoutMs
                : Math.max(3, cfg.timeoutSeconds()) * 1000;
        String endpoint = completionsUrl(cfg.baseUrl());
        String bearer = hasKey ? cfg.apiKey() : "ollama";

        return invokeWithRetry(endpoint, bearer, model, systemPrompt, userPrompt, jsonMode, 1500, readTimeoutMs);
    }

    /** 发送短超时探测请求，校验供应商连通性与密钥有效性。 */
    public TestResult testConnection(AiConfigService.AiRuntimeConfig cfg) {
        long start = System.currentTimeMillis();
        if (cfg == null) {
            return new TestResult(false, 0L, "", "配置为空");
        }
        AiConfigService.ProviderPreset preset = AiConfigService.presetOf(cfg.provider());
        boolean hasKey = cfg.apiKey() != null && !cfg.apiKey().isBlank();
        if (preset.requiresKey() && !hasKey) {
            return new TestResult(false, 0L, cfg.fastModel(), "未配置 API Key");
        }
        String endpoint = completionsUrl(cfg.baseUrl());
        String model = cfg.fastModel();
        String bearer = hasKey ? cfg.apiKey() : "ollama";
        int readTimeoutMs = overrideReadTimeoutMs > 0
                ? Math.min(overrideReadTimeoutMs, TEST_TIMEOUT_SECONDS * 1000)
                : TEST_TIMEOUT_SECONDS * 1000;

        try {
            RestClient client = buildClient(Math.min(connectTimeoutMs, 5_000), readTimeoutMs, endpoint);
            Map<String, Object> body = buildRequestBody(model, null, "Reply with OK.", false, 16);
            Map<?, ?> resp = client.post()
                    .uri(endpoint)
                    .header("Authorization", "Bearer " + bearer)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            String content = extractContent(resp);
            long latency = System.currentTimeMillis() - start;
            if (content == null || content.isBlank()) {
                return new TestResult(false, latency, model, "响应为空");
            }
            return new TestResult(true, latency, model, "连接成功：" + content.trim());
        } catch (RestClientResponseException e) {
            long latency = System.currentTimeMillis() - start;
            return new TestResult(false, latency, model,
                    "HTTP " + e.getStatusCode().value() + "：" + trimMessage(e.getResponseBodyAsString()));
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - start;
            return new TestResult(false, latency, model, "连接失败：" + trimMessage(e.getMessage()));
        }
    }

    /** 容忍 ```json 代码块与前后说明文字，提取最外层 JSON 对象。 */
    public static String extractJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim();
        // 去掉 markdown 代码块围栏
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline >= 0) {
                cleaned = cleaned.substring(firstNewline + 1);
            }
            int closingFence = cleaned.lastIndexOf("```");
            if (closingFence >= 0) {
                cleaned = cleaned.substring(0, closingFence);
            }
            cleaned = cleaned.trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return cleaned.substring(start, end + 1);
    }

    private String invokeWithRetry(String endpoint, String bearer, String model,
            String systemPrompt, String userPrompt, boolean jsonMode, int maxTokens, int readTimeoutMs) {
        RestClient client = buildClient(connectTimeoutMs, readTimeoutMs, endpoint);
        boolean useJsonFormat = jsonMode;
        boolean droppedJsonFormat = false;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                Map<String, Object> body = buildRequestBody(model, systemPrompt, userPrompt, useJsonFormat, maxTokens);
                Map<?, ?> resp = client.post()
                        .uri(endpoint)
                        .header("Authorization", "Bearer " + bearer)
                        .header("Content-Type", "application/json; charset=utf-8")
                        .body(body)
                        .retrieve()
                        .body(Map.class);
                return extractContent(resp);
            } catch (RestClientResponseException e) {
                int code = e.getStatusCode().value();
                // 供应商不支持 response_format: json_object 时自动降级重试一次
                if (code == 400 && useJsonFormat && !droppedJsonFormat) {
                    log.warn("AI 模型 {} 拒绝 response_format=json_object (HTTP 400)，降级为纯文本重试", model);
                    useJsonFormat = false;
                    droppedJsonFormat = true;
                    attempt--; // 不计入常规退避重试次数
                    continue;
                }
                boolean retryable = code == 429 || (code >= 500 && code < 600);
                if (retryable && attempt < MAX_RETRIES) {
                    long wait = backoffMillis(attempt);
                    log.warn("AI 调用返回 HTTP {} (第 {}/{} 次)，{}ms 后重试", code, attempt + 1, MAX_RETRIES, wait);
                    sleepQuietly(wait);
                    continue;
                }
                log.error("AI 调用失败（model={}, HTTP {}）：{}", model, code, trimMessage(e.getResponseBodyAsString()));
                return null;
            } catch (ResourceAccessException e) {
                if (attempt < MAX_RETRIES) {
                    long wait = backoffMillis(attempt);
                    log.warn("AI 网络/超时异常 (model={}, 第 {}/{} 次)：{}，{}ms 后重试",
                            model, attempt + 1, MAX_RETRIES, trimMessage(e.getMessage()), wait);
                    sleepQuietly(wait);
                    continue;
                }
                log.error("AI 网络/超时失败（model={}）：{}", model, trimMessage(e.getMessage()));
                return null;
            } catch (Exception e) {
                log.error("AI 调用发生未预期异常（model={}）：{}", model, trimMessage(e.getMessage()));
                return null;
            }
        }
        return null;
    }

    private RestClient buildClient(int connectMs, int readMs, String endpoint) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectMs));
        factory.setReadTimeout(Duration.ofMillis(readMs));
        Proxy proxy = resolveProxyFor(endpoint);
        if (proxy != null) {
            factory.setProxy(proxy);
        }
        return RestClient.builder().requestFactory(factory).build();
    }

    /** 自动解析代理：回环地址直连，外网依次读 AI_PROXY/HTTPS_PROXY/HTTP_PROXY 及系统代理。 */
    private static Proxy resolveProxyFor(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(endpoint.trim());
            String host = uri.getHost();
            if (host != null && isLoopbackHost(host)) {
                return Proxy.NO_PROXY;
            }
            for (String envName : new String[] {"AI_PROXY", "HTTPS_PROXY", "HTTP_PROXY", "https_proxy", "http_proxy"}) {
                String raw = System.getenv(envName);
                if (raw != null && !raw.isBlank()) {
                    Proxy parsed = parseHttpProxy(raw.trim());
                    if (parsed != null) {
                        return parsed;
                    }
                }
            }
            // 双击 exe 启动时继承不到终端环境变量，回退读取 OS 系统代理（Clash/v2ray 等）
            System.setProperty("java.net.useSystemProxies", "true");
            List<Proxy> proxies = ProxySelector.getDefault().select(uri);
            if (proxies != null && !proxies.isEmpty()) {
                return proxies.get(0);
            }
        } catch (Exception ignored) {
            // 代理配置异常时回退直连，避免阻断 AI 调用
        }
        return null;
    }

    private static boolean isLoopbackHost(String host) {
        String h = host.toLowerCase();
        return "localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h) || "[::1]".equals(h);
    }

    private static Proxy parseHttpProxy(String raw) {
        String normalized = raw.contains("://") ? raw : "http://" + raw;
        URI pUri = URI.create(normalized);
        String pHost = pUri.getHost();
        int pPort = pUri.getPort();
        if (pHost == null || pHost.isBlank() || pPort <= 0) {
            return null;
        }
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(pHost, pPort));
    }

    private static Map<String, Object> buildRequestBody(String model, String systemPrompt,
            String userPrompt, boolean jsonMode, int maxTokens) {
        List<Map<String, String>> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(Map.of("role", "system", "content", systemPrompt));
        }
        messages.add(Map.of("role", "user", "content", userPrompt));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("max_tokens", maxTokens);
        if (jsonMode) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        return body;
    }

    private static String extractContent(Map<?, ?> resp) {
        if (resp == null) {
            return null;
        }
        Object rawChoices = resp.get("choices");
        if (!(rawChoices instanceof List<?> choices) || choices.isEmpty()) {
            return null;
        }
        Object firstObj = choices.get(0);
        if (!(firstObj instanceof Map<?, ?> first)) {
            return null;
        }
        Object msgObj = first.get("message");
        if (!(msgObj instanceof Map<?, ?> msg)) {
            return null;
        }
        Object content = msg.get("content");
        return content instanceof String s ? s : null;
    }

    private static String completionsUrl(String baseUrl) {
        String clean = (baseUrl == null || baseUrl.isBlank()) ? "https://api.siliconflow.cn/v1" : baseUrl.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.endsWith("/chat/completions")) {
            return clean;
        }
        return clean + "/chat/completions";
    }

    private long backoffMillis(int attempt) {
        return initialBackoffMs * (1L << attempt);
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static String trimMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "无详情";
        }
        String flat = raw.replaceAll("\\s+", " ").trim();
        return flat.length() <= 160 ? flat : flat.substring(0, 160) + "…";
    }
}
