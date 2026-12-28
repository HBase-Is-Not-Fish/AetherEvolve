package com.zhiyong.HuJing.AetherEvolve.update;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import com.zhiyong.HuJing.AetherEvolve.CoreVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Read-only GitHub Releases discovery for the update center. No token is ever returned to the browser.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-28
 */
@Service
public class GitHubReleaseService {
    private static final Pattern REPO = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    private static final Pattern VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$");
    private final ObjectMapper mapper;
    private final String repository;
    private final String apiBase;
    private final String token;
    private final long cacheTtlMillis;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final Object lock = new Object();
    private Cached cached;

    public GitHubReleaseService(ObjectMapper mapper,
                                 @Value("${aether.update.github.repo:HBase-Is-Not-Fish/AetherEvolve}") String repository,
                                 @Value("${aether.update.github.api-base:https://api.github.com}") String apiBase,
                                 @Value("${aether.update.github.token:}") String token,
                                 @Value("${aether.update.github.cache-ttl-seconds:60}") long cacheTtlSeconds) {
        if (!REPO.matcher(repository).matches()) {
            throw new IllegalArgumentException("aether.update.github.repo must be owner/repo");
        }
        this.mapper = mapper;
        this.repository = repository;
        this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        this.token = token == null ? "" : token.trim();
        this.cacheTtlMillis = Math.max(0, cacheTtlSeconds) * 1000;
    }

    public Map<String, Object> discover(boolean forceRefresh) {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            boolean cacheHit = !forceRefresh && cached != null && now - cached.fetchedAtMillis < cacheTtlMillis;
            if (!cacheHit) {
                Map<String, Object> fresh = fetch();
                cached = new Cached(now, fresh);
            }
            Map<String, Object> result = new LinkedHashMap<>(cached.value());
            result.put("cached", cacheHit);
            return result;
        }
    }

    public String repository() {
        return repository;
    }

    public String htmlUrl() {
        return "https://github.com/" + repository + "/releases";
    }

    private Map<String, Object> fetch() {
        String url = apiBase + "/repos/" + repository + "/releases?per_page=30";
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", "AetherEvolve-updater/" + CoreVersion.VERSION)
                    .GET();
        } catch (Exception exception) {
            throw discoveryError("GitHub仓库地址配置不合法: " + repository, false);
        }
        if (!token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response;
        try {
            response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception exception) {
            throw discoveryError("无法访问GitHub Releases API（" + exception.getClass().getSimpleName() + "）。可手动打开 " + htmlUrl() + " 或填写已知资产URL。", true);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            String remaining = response.headers().firstValue("X-RateLimit-Remaining").orElse("");
            String reset = response.headers().firstValue("X-RateLimit-Reset").orElse("");
            String hint = (status == 403 || status == 429) && !remaining.isBlank() && "0".equals(remaining)
                    ? "（GitHub API匿名额度用尽，reset=" + reset + "；可稍后重试或直接使用Release页面的资产URL）"
                    : "";
            throw discoveryError("GitHub Releases API 返回HTTP " + status + hint + "；可手动打开 " + htmlUrl() + "。", status >= 500 || status == 403 || status == 429);
        }
        try {
            JsonNode array = mapper.readTree(response.body());
            if (!array.isArray()) {
                throw new IllegalArgumentException("response is not an array");
            }
            List<Map<String, Object>> releases = new ArrayList<>();
            Map<String, Object> latestCompiled = null;
            Map<String, Object> latestRelease = null;
            for (JsonNode node : array) {
                if (node.path("draft").asBoolean(false)) {
                    continue;
                }
                Map<String, Object> release = parseRelease(node);
                if (release == null) {
                    continue;
                }
                releases.add(release);
                if (latestRelease == null || compareRelease(latestRelease, release) < 0) {
                    latestRelease = release;
                }
                if (Boolean.TRUE.equals(release.get("compiled")) && (latestCompiled == null || compareRelease(latestCompiled, release) < 0)) {
                    latestCompiled = release;
                }
            }
            List<Map<String, Object>> compiled = releases.stream().filter(item -> Boolean.TRUE.equals(item.get("compiled"))).toList();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("repository", repository);
            result.put("htmlUrl", htmlUrl());
            result.put("fetchedAt", Instant.now().toString());
            result.put("currentVersion", CoreVersion.VERSION);
            result.put("releases", releases);
            result.put("compiledReleases", compiled);
            result.put("latestCompiled", latestCompiled);
            result.put("latestRelease", latestRelease);
            boolean updateAvailable = latestCompiled != null && ReleasePackageInspector.isVersion(String.valueOf(latestCompiled.get("version")))
                    && UpdateManager.compareVersions(String.valueOf(latestCompiled.get("version")), CoreVersion.VERSION) > 0;
            result.put("updateAvailable", updateAvailable);
            return result;
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw discoveryError("GitHub Releases 返回无法解析: " + exception.getMessage(), true);
        }
    }

    private Map<String, Object> parseRelease(JsonNode node) {
        String tag = node.path("tag_name").asText("");
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        if (!VERSION.matcher(version).matches()) {
            return null;
        }
        String htmlUrl = node.path("html_url").asText("https://github.com/" + repository + "/releases/tag/" + tag);
        String title = node.path("name").asText("");
        if (title.isBlank()) {
            title = tag;
        }
        Map<String, Object> asset = null;
        List<Map<String, Object>> assets = new ArrayList<>();
        String expectedZip = "aether-evolve-" + version + ".zip";
        for (JsonNode item : node.path("assets")) {
            String name = item.path("name").asText("");
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("name", name);
            summary.put("url", item.path("browser_download_url").asText(""));
            summary.put("size", item.path("size").asLong(0));
            summary.put("digest", item.path("digest").asText(""));
            assets.add(summary);
            if (expectedZip.equals(name)) {
                asset = new LinkedHashMap<>();
                asset.put("name", name);
                asset.put("url", item.path("browser_download_url").asText(""));
                asset.put("size", item.path("size").asLong(0));
                String digest = item.path("digest").asText("");
                asset.put("sha256", digest.startsWith("sha256:") ? digest.substring("sha256:".length()) : "");
            }
        }
        boolean compiled = asset != null && !String.valueOf(asset.get("url")).isBlank();
        Map<String, Object> release = new LinkedHashMap<>();
        release.put("tag", tag);
        release.put("version", version);
        release.put("title", title);
        release.put("prerelease", node.path("prerelease").asBoolean(false));
        release.put("publishedAt", node.path("published_at").asText(""));
        release.put("htmlUrl", htmlUrl);
        release.put("notesPreview", preview(node.path("body").asText("")));
        release.put("sourceZipUrl", "https://github.com/" + repository + "/archive/refs/tags/" + tag + ".zip");
        release.put("sourceTarGzUrl", "https://github.com/" + repository + "/archive/refs/tags/" + tag + ".tar.gz");
        release.put("compiled", compiled);
        release.put("packageAsset", asset);
        release.put("assets", assets);
        release.put("sourceOnly", !compiled);
        return release;
    }

    private static int compareRelease(Map<String, Object> left, Map<String, Object> right) {
        return UpdateManager.compareVersions(String.valueOf(left.get("version")), String.valueOf(right.get("version")));
    }

    private static String preview(String notes) {
        if (notes == null) {
            return "";
        }
        String compact = notes.replace("\r", "").trim();
        return compact.length() <= 240 ? compact : compact.substring(0, 237) + "...";
    }

    private static ApiException discoveryError(String message, boolean retryable) {
        return new ApiException(HttpStatus.BAD_GATEWAY, "GITHUB_DISCOVERY_FAILED", message, retryable);
    }

    private record Cached(long fetchedAtMillis, Map<String, Object> value) {
    }
}
