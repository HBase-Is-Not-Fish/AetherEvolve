package com.zhiyong.HuJing.AetherEvolve.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UpdateAndObservabilityIntegrationTest {
    private static final Path WORK_ROOT = createWorkRoot();
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int port;
    private String token;

    private static Path createWorkRoot() {
        try {
            return Files.createTempDirectory("aether-update-observability-").toAbsolutePath().normalize();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("aether.work-root", () -> WORK_ROOT.toString());
        registry.add("aether.update.root", () -> WORK_ROOT.resolve("updates").toString());
    }

    @BeforeEach
    void login() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"AetherEvolve\",\"password\":\"123456\"}")).build();
        JsonNode body = MAPPER.readTree(client.send(request, HttpResponse.BodyHandlers.ofString()).body());
        token = body.path("accessToken").asText();
        assertFalse(token.isBlank());
    }

    private JsonNode get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Authorization", "Bearer " + token).GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(response.body());
    }

    @Test
    void updateStatusAdvertisesCoreAndReservedPluginKindsWithoutPretendingPluginInstall() throws Exception {
        JsonNode status = get("/api/v1/updates");
        assertTrue(status.path("ok").asBoolean());
        assertEquals("0.0.5.2", status.path("currentVersion").asText());
        assertFalse(status.path("supervisorMode").asBoolean());
        assertEquals("core", status.path("supportedKinds").get(0).asText());
        assertTrue(status.path("reservedKinds").toString().contains("plugin-library"));
        assertTrue(status.path("packageFormat").path("legacyZipSupported").asBoolean());
        assertEquals("aether-release.json", status.path("packageFormat").path("manifest").asText());
        assertTrue(status.path("installed").isArray());
    }

    @Test
    void observabilityReturnsRealHostMetricsWithAdaptiveModeAndPersistentTokenLedger() throws Exception {
        JsonNode light = get("/api/v1/observability/overview?mode=light");
        assertTrue(light.path("ok").asBoolean());
        assertEquals("0.0.5.2", light.path("coreVersion").asText());
        assertEquals(5000, light.path("refresh").path("intervalMs").asInt());
        assertNotNull(light.path("memory").path("totalBytes"));
        assertTrue(light.path("memory").path("totalBytes").asLong() > 0);
        assertTrue(light.path("disk").path("available").asBoolean());
        assertTrue(light.path("disk").path("totalBytes").asLong() > 0);
        assertTrue(light.path("cpu").has("usagePercent"));
        assertTrue(light.path("diskIo").has("readBytesPerSec"));
        assertTrue(light.path("networkIo").has("receivedBytesPerSec"));
        JsonNode tokens = light.path("tokens");
        assertTrue(tokens.path("available").asBoolean());
        assertTrue(tokens.path("reason").isNull());
        assertEquals(0, tokens.path("requests").asInt());
        assertEquals(0, tokens.path("totalTokens").asInt());
        assertEquals("USD", tokens.path("currency").asText());
        assertTrue(tokens.path("byModel").isArray());
        assertTrue(tokens.path("byModel").isEmpty());
        assertTrue(tokens.path("pricing").has("tablePolicy"));
        JsonNode pro = get("/api/v1/observability/overview?mode=pro");
        assertEquals(1000, pro.path("refresh").path("intervalMs").asInt());
        assertEquals("pro", pro.path("refresh").path("mode").asText());
    }
}
