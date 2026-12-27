package com.planet.evolution.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.service.AiConfigService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class AiNarratorTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private AiNarrator startStub(String fastModel, String smartModel,
            com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", handler);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

        AiConfigService cfg = new AiConfigService(tempDir.resolve("ai.json"), k -> null, mapper);
        cfg.update(new AiConfigService.UpdateRequest(
                "openai", baseUrl, fastModel, smartModel, "sk-testkey1234", false, 5));
        AiNarrator narrator = new AiNarrator(cfg);
        narrator.configureForTest(500, 600, 10L);
        return narrator;
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Test
    void routesFastVsSmartAndSeparatesSystemAndUserMessages() throws Exception {
        List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
        AiNarrator narrator = startStub("fast-model", "smart-model", ex -> {
            requests.add(mapper.readTree(ex.getRequestBody()));
            writeJson(ex, 200, """
                    {"choices":[{"message":{"content":"```json\\n{\\"action\\":\\"ask\\",\\"reply\\":\\"ok\\"}\\n```"}}]}
                    """);
        });

        String fastOut = narrator.narrate("chronicle prompt");
        String smartOut = narrator.narrate("SYS_RULES", "USER_STATE", AiNarrator.ModelTier.SMART, true);

        assertEquals(2, requests.size());
        assertEquals("fast-model", requests.get(0).path("model").asText());
        assertEquals(1, requests.get(0).path("messages").size());
        assertEquals("user", requests.get(0).path("messages").get(0).path("role").asText());

        assertEquals("smart-model", requests.get(1).path("model").asText());
        assertEquals("system", requests.get(1).path("messages").get(0).path("role").asText());
        assertEquals("SYS_RULES", requests.get(1).path("messages").get(0).path("content").asText());
        assertEquals("user", requests.get(1).path("messages").get(1).path("role").asText());
        assertEquals("json_object", requests.get(1).path("response_format").path("type").asText());

        assertTrue(fastOut.contains("action"));
        assertEquals("{\"action\":\"ask\",\"reply\":\"ok\"}", AiNarrator.extractJson(smartOut));
    }

    @Test
    void retriesOn429ThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        AiNarrator narrator = startStub("fast-m", "smart-m", ex -> {
            if (calls.incrementAndGet() == 1) {
                writeJson(ex, 429, "{\"error\":\"rate limited\"}");
            } else {
                writeJson(ex, 200, "{\"choices\":[{\"message\":{\"content\":\"recovered\"}}]}");
            }
        });

        String out = narrator.narrate("hi");
        assertEquals("recovered", out);
        assertEquals(2, calls.get());
    }

    @Test
    void fallsBackWithoutResponseFormatOnHttp400() throws Exception {
        List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
        AiNarrator narrator = startStub("fast-m", "smart-m", ex -> {
            JsonNode body = mapper.readTree(ex.getRequestBody());
            requests.add(body);
            if (body.has("response_format")) {
                writeJson(ex, 400, "{\"error\":\"response_format unsupported\"}");
            } else {
                writeJson(ex, 200, "{\"choices\":[{\"message\":{\"content\":\"{\\\"ok\\\":true}\"}}]}");
            }
        });

        String out = narrator.narrate("SYS", "USR", AiNarrator.ModelTier.SMART, true);
        assertEquals("{\"ok\":true}", out);
        assertEquals(2, requests.size());
        assertTrue(requests.get(0).has("response_format"));
        assertFalse(requests.get(1).has("response_format"));
    }

    @Test
    void failsFastOnReadTimeoutWithoutHanging() throws Exception {
        AiNarrator narrator = startStub("fast-m", "smart-m", ex -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            writeJson(ex, 200, "{\"choices\":[{\"message\":{\"content\":\"too late\"}}]}");
        });
        narrator.configureForTest(200, 150, 10L);

        long start = System.currentTimeMillis();
        String out = narrator.narrate("hi");
        long elapsed = System.currentTimeMillis() - start;

        assertNull(out);
        assertTrue(elapsed < 3000, "Expected fast timeout failure, took " + elapsed + "ms");
    }

    @Test
    void extractsJsonFromSurroundingProseAndFences() {
        assertEquals("{\"a\":1}", AiNarrator.extractJson("Here you go:\n{\"a\":1}\nDone!"));
        assertEquals("{\"b\":2}", AiNarrator.extractJson("```json\n{\"b\":2}\n```"));
        assertNull(AiNarrator.extractJson("no json here"));
    }
}
