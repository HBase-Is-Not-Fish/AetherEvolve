package com.zhiyong.HuJing.AetherEvolve.update;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads only referenced bytes from an update zip; never extracts archive paths to the filesystem.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
@Component
public class ReleasePackageInspector {
    public static final int SCHEMA_VERSION = 1;
    public static final long MAX_PACKAGE_BYTES = 180L * 1024 * 1024;
    public static final long MAX_JAR_BYTES = 160L * 1024 * 1024;
    private static final Pattern VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$");
    private static final Pattern LEGACY_ROOT = Pattern.compile("^aether-evolve-([0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+)$");
    private static final Set<String> KINDS = Set.of("core", "plugin", "plugin-library");
    private final ObjectMapper mapper;

    public ReleasePackageInspector(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ReleasePackage inspect(Path archive) {
        try {
            long archiveBytes = Files.size(archive);
            if (archiveBytes <= 0 || archiveBytes > MAX_PACKAGE_BYTES) {
                throw invalid("更新包大小必须在1.." + MAX_PACKAGE_BYTES + " bytes之间");
            }
            String archiveSha = digest(archive);
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                String root = null;
                Set<String> names = new HashSet<>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!names.add(name)) {
                        throw invalid("更新包存在重复条目: " + name);
                    }
                    String normalized = validateEntryName(name);
                    if (normalized.isEmpty()) {
                        continue;
                    }
                    int slash = normalized.indexOf('/');
                    String first = slash < 0 ? normalized : normalized.substring(0, slash);
                    if (root == null) {
                        root = first;
                    } else if (!root.equals(first)) {
                        throw invalid("更新包必须只有一个顶层目录，发现额外顶层项: " + first);
                    }
                }
                if (root == null) {
                    throw invalid("更新包为空");
                }
                ZipEntry manifestEntry = zip.getEntry(root + "/aether-release.json");
                if (manifestEntry != null) {
                    return inspectManifest(zip, archiveSha, archiveBytes, root, manifestEntry);
                }
                return inspectLegacy(zip, archiveSha, archiveBytes, root);
            }
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("无法读取更新包: " + exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }
    }

    private ReleasePackage inspectManifest(ZipFile zip, String archiveSha, long archiveBytes, String root, ZipEntry manifestEntry) throws Exception {
        JsonNode manifest;
        try (InputStream input = zip.getInputStream(manifestEntry)) {
            manifest = mapper.readTree(input.readAllBytes());
        } catch (Exception exception) {
            throw invalid("aether-release.json不是合法JSON");
        }
        int schemaVersion = manifest.path("schemaVersion").asInt(-1);
        if (schemaVersion != SCHEMA_VERSION) {
            throw invalid("不支持的更新包schemaVersion: " + schemaVersion);
        }
        String kind = manifest.path("kind").asText("");
        if (!KINDS.contains(kind)) {
            throw invalid("不支持的更新包kind: " + kind);
        }
        String version = manifest.path("version").asText("");
        if (!VERSION.matcher(version).matches()) {
            throw invalid("更新包version必须为X.Y.Z.A数字版本: " + version);
        }
        String id = manifest.path("id").asText("core".equals(kind) ? "aether-evolve" : "");
        if (id.isBlank()) {
            throw invalid("更新包缺少id");
        }
        String title = manifest.path("title").asText(id);
        String minUpdater = manifest.path("minUpdaterVersion").asText("");
        if (!minUpdater.isBlank() && !VERSION.matcher(minUpdater).matches()) {
            throw invalid("minUpdaterVersion格式不合法");
        }
        String sourceTag = manifest.path("source").path("tag").asText("");
        String sourceCommit = manifest.path("source").path("commit").asText("");
        int declaredPlugins = manifest.path("plugins").isArray() ? manifest.path("plugins").size() : 0;
        if (!"core".equals(kind)) {
            return new ReleasePackage(archiveSha, archiveBytes, false, schemaVersion, kind, id, version, title, root, "", "", 0,
                    List.of(), minUpdater, sourceTag, sourceCommit, declaredPlugins);
        }
        JsonNode entry = manifest.path("entry");
        String jarPath = entry.path("jar").asText("");
        String jarSha = normalizeSha(entry.path("sha256").asText(""));
        if (jarPath.isBlank() || jarSha == null) {
            throw invalid("core清单缺少entry.jar或entry.sha256");
        }
        VerifiedJar verified = verifyZipEntry(zip, root, jarPath, jarSha, entry.path("size").asLong(-1));
        List<ReleasePackage.Artifact> artifacts = new ArrayList<>();
        JsonNode declaredArtifacts = manifest.path("artifacts");
        if (declaredArtifacts.isArray()) {
            for (JsonNode item : declaredArtifacts) {
                String path = item.path("path").asText("");
                String sha = normalizeSha(item.path("sha256").asText(""));
                long bytes = item.path("size").asLong(item.path("bytes").asLong(-1));
                if (path.isBlank() || sha == null) {
                    throw invalid("artifacts条目缺少path/sha256");
                }
                VerifiedJar checked = path.equals(jarPath) ? new VerifiedJar(verified.bytes(), verified.sha256())
                        : verifyZipEntry(zip, root, path, sha, bytes);
                artifacts.add(new ReleasePackage.Artifact(path, item.path("role").asText("artifact"), checked.sha256(), checked.bytes()));
            }
        }
        if (artifacts.stream().noneMatch(item -> item.path().equals(jarPath))) {
            artifacts.add(new ReleasePackage.Artifact(jarPath, "executable-jar", verified.sha256(), verified.bytes()));
        }
        return new ReleasePackage(archiveSha, archiveBytes, false, schemaVersion, kind, id, version, title, root, jarPath, verified.sha256(), verified.bytes(),
                List.copyOf(artifacts), minUpdater, sourceTag, sourceCommit, declaredPlugins);
    }

    private ReleasePackage inspectLegacy(ZipFile zip, String archiveSha, long archiveBytes, String root) throws Exception {
        Matcher matcher = LEGACY_ROOT.matcher(root);
        if (!matcher.matches()) {
            throw invalid("没有aether-release.json，且顶层目录不是aether-evolve-X.Y.Z.A的旧包格式");
        }
        String version = matcher.group(1);
        String jarPath = "lib/aether-" + version + ".jar";
        ZipEntry entry = zip.getEntry(root + "/" + jarPath);
        if (entry == null || entry.isDirectory()) {
            throw invalid("旧包缺少 " + root + "/" + jarPath);
        }
        VerifiedJar verified = verifyZipEntry(zip, root, jarPath, null, -1);
        List<ReleasePackage.Artifact> artifacts = List.of(new ReleasePackage.Artifact(jarPath, "executable-jar", verified.sha256(), verified.bytes()));
        return new ReleasePackage(archiveSha, archiveBytes, true, 0, "core", "aether-evolve", version, "Legacy portable package", root,
                jarPath, verified.sha256(), verified.bytes(), artifacts, "", "", "", 0);
    }

    private VerifiedJar verifyZipEntry(ZipFile zip, String root, String relativePath, String expectedSha, long expectedBytes) throws Exception {
        String normalized = validateEntryName(relativePath);
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.contains("..")) {
            throw invalid("清单里的文件路径不合法: " + relativePath);
        }
        ZipEntry entry = zip.getEntry(root + "/" + normalized);
        if (entry == null || entry.isDirectory()) {
            throw invalid("更新包缺少清单引用的文件: " + relativePath);
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        byte[] buffer = new byte[8192];
        try (InputStream input = zip.getInputStream(entry)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                bytes += read;
                if (bytes > MAX_JAR_BYTES) {
                    throw invalid("更新包内文件过大: " + relativePath);
                }
                digest.update(buffer, 0, read);
            }
        }
        String sha = HexFormat.of().formatHex(digest.digest());
        if (expectedSha != null && !expectedSha.equals(sha)) {
            throw invalid("更新包内文件SHA-256不符: " + relativePath);
        }
        if (expectedBytes >= 0 && expectedBytes != bytes) {
            throw invalid("更新包内文件大小不符: " + relativePath);
        }
        return new VerifiedJar(bytes, sha);
    }

    private static String validateEntryName(String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.replace('\\', '/');
        if (name.startsWith("/") || name.matches("^[A-Za-z]:.*")) {
            throw invalid("更新包包含绝对路径: " + raw);
        }
        boolean directory = name.endsWith("/");
        String[] parts = name.split("/");
        List<String> clean = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() && directory) {
                continue;
            }
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw invalid("更新包包含不安全路径: " + raw);
            }
            clean.add(part);
        }
        return String.join("/", clean);
    }

    private static String normalizeSha(String raw) {
        if (raw == null || !raw.matches("(?i)[0-9a-f]{64}")) {
            return null;
        }
        return raw.toLowerCase(Locale.ROOT);
    }

    public static String digest(Path path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public void copyJar(Path archive, ReleasePackage releasePackage, Path destination) {
        try {
            Files.createDirectories(destination.toAbsolutePath().getParent());
            Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp-" + ProcessHandle.current().pid());
            try (ZipFile zip = new ZipFile(archive.toFile()); InputStream input = zip.getInputStream(zip.getEntry(releasePackage.rootDirectory() + "/" + releasePackage.entryJarPath()));
                 OutputStream output = Files.newOutputStream(temporary, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                if (input == null) {
                    throw invalid("更新包中找不到执行jar");
                }
                byte[] buffer = new byte[8192];
                long total = 0;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_JAR_BYTES) {
                        throw invalid("更新包内执行jar过大");
                    }
                    output.write(buffer, 0, read);
                }
                if (total != releasePackage.entryJarBytes() || !digest(temporary).equals(releasePackage.entryJarSha256())) {
                    throw invalid("更新包执行jar复制校验失败");
                }
            }
            try {
                Files.move(temporary, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
                Files.move(temporary, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("无法暂存候选jar: " + exception.getMessage(), exception);
        }
    }

    public static boolean isVersion(String value) {
        return value != null && VERSION.matcher(value).matches();
    }

    private record VerifiedJar(long bytes, String sha256) {
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "PACKAGE_INVALID", message);
    }
}
