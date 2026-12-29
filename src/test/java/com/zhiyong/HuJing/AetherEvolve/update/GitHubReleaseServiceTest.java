package com.zhiyong.HuJing.AetherEvolve.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.sun.net.httpserver.HttpServer;
import com.zhiyong.HuJing.AetherEvolve.ApiException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class GitHubReleaseServiceTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/repos/acme/aether/releases", exchange -> {
            requests.incrementAndGet();
            String json = """
                    [
                      {"tag_name":"v0.1.0.0","name":"Observability preview","draft":false,"prerelease":true,"html_url":"https://github.com/acme/aether/releases/tag/v0.1.0.0","published_at":"2026-12-28T00:00:00Z","body":"Source-only preview notes","assets":[]},
                      {"tag_name":"v0.0.7.0","name":"DAG follow-up","draft":false,"prerelease":false,"html_url":"https://github.com/acme/aether/releases/tag/v0.0.7.0","published_at":"2026-12-27T00:00:00Z","body":"Compiled release notes","assets":[{"name":"aether-evolve-0.0.7.0.zip","browser_download_url":"https://github.com/acme/aether/releases/download/v0.0.7.0/aether-evolve-0.0.7.0.zip","size":123456,"digest":"sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]},
                      {"tag_name":"v0.0.3.0","name":"Update center","draft":false,"prerelease":true,"html_url":"https://github.com/acme/aether/releases/tag/v0.0.3.0","published_at":"2026-12-26T00:00:00Z","body":"Current candidate full release notes","assets":[{"name":"aether-evolve-0.0.3.0.zip","browser_download_url":"https://github.com/acme/aether/releases/download/v0.0.3.0/aether-evolve-0.0.3.0.zip","size":42000000,"digest":"sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}]},
                      {"tag_name":"v0.0.2.0","name":"DAG","draft":false,"prerelease":true,"html_url":"https://github.com/acme/aether/releases/tag/v0.0.2.0","published_at":"2026-12-26T00:00:00Z","body":"Source-only DAG notes","assets":[]},
                      {"tag_name":"v9.9.9.9","name":"Draft must be hidden","draft":true,"prerelease":false,"html_url":"https://github.com/acme/aether/releases/tag/v9.9.9.9","assets":[{"name":"aether-evolve-9.9.9.9.zip","browser_download_url":"https://example.invalid/x.zip","size":1,"digest":""}]},
                      {"tag_name":"not-a-version","name":"Other tag","draft":false,"prerelease":false,"assets":[]}
                    ]
                    """;
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void discoversCompiledAndSourceOnlyReleasesWithCacheAndDigest() {
        GitHubReleaseService service = new GitHubReleaseService(mapper, "acme/aether", base, "", 60);
        Map<String, Object> first = service.discover(false);
        assertFalse((Boolean) first.get("cached"));
        assertEquals("acme/aether", first.get("repository"));
        Map<String, Object> latestCompiled = (Map<String, Object>) first.get("latestCompiled");
        assertEquals("0.0.7.0", latestCompiled.get("version"));
        assertEquals(Boolean.TRUE, latestCompiled.get("compiled"));
        Map<String, Object> asset = (Map<String, Object>) latestCompiled.get("packageAsset");
        assertEquals("aether-evolve-0.0.7.0.zip", asset.get("name"));
        assertEquals("a".repeat(64), asset.get("sha256"));
        assertEquals(Boolean.TRUE, first.get("updateAvailable"));
        assertEquals(2, ((java.util.List<?>) first.get("compiledReleases")).size());
        Map<String, Object> latestRelease = (Map<String, Object>) first.get("latestRelease");
        assertEquals("0.1.0.0", latestRelease.get("version"));
        assertEquals(Boolean.TRUE, latestRelease.get("sourceOnly"));
        assertEquals("https://github.com/acme/aether/archive/refs/tags/v0.1.0.0.zip", latestRelease.get("sourceZipUrl"));
        Map<String, Object> olderCompiled = ((java.util.List<Map<String, Object>>) first.get("compiledReleases")).get(1);
        assertEquals("0.0.3.0", olderCompiled.get("version"));
        assertEquals("Current candidate full release notes", olderCompiled.get("notesPreview"));

        Map<String, Object> second = service.discover(false);
        assertEquals(Boolean.TRUE, second.get("cached"));
        assertEquals(1, requests.get());
        Map<String, Object> refreshed = service.discover(true);
        assertEquals(Boolean.FALSE, refreshed.get("cached"));
        assertEquals(2, requests.get());
    }

    @Test
    void reportsDiscoveryFailureWithoutLeakingOrPretending() {
        GitHubReleaseService service = new GitHubReleaseService(mapper, "acme/aether", base + "/missing-prefix", "", 60);
        ApiException error = assertThrows(ApiException.class, () -> service.discover(true));
        assertEquals("GITHUB_DISCOVERY_FAILED", error.code());
        assertEquals(HttpStatus.BAD_GATEWAY, error.status());
        assertTrue(error.getMessage().contains("releases"));
    }
}
