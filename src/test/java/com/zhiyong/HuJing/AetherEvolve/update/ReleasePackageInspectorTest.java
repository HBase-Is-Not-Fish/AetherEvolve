package com.zhiyong.HuJing.AetherEvolve.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import com.zhiyong.HuJing.AetherEvolve.ApiException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class ReleasePackageInspectorTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final ReleasePackageInspector inspector = new ReleasePackageInspector(mapper);

    @TempDir
    Path temp;

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private Path zip(String name, Map<String, byte[]> entries) throws IOException {
        Path file = temp.resolve(name);
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
        return file;
    }

    @Test
    void validatesNewManifestAndAllDeclaredArtifacts() throws Exception {
        byte[] jar = "not-executed-by-inspector".getBytes(StandardCharsets.UTF_8);
        String version = "1.2.3.4";
        String root = "aether-evolve-" + version;
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("kind", "core");
        manifest.put("id", "aether-evolve");
        manifest.put("version", version);
        manifest.put("minUpdaterVersion", "0.0.3.0");
        manifest.put("entry", Map.of("jar", "lib/aether-" + version + ".jar", "sha256", sha(jar), "size", jar.length));
        manifest.put("artifacts", java.util.List.of(Map.of("path", "lib/aether-" + version + ".jar", "role", "executable-jar", "sha256", sha(jar), "size", jar.length)));
        manifest.put("plugins", java.util.List.of(Map.of("id", "future.plugin")));
        Path archive = zip("new.zip", Map.of(root + "/aether-release.json", mapper.writeValueAsBytes(manifest), root + "/lib/aether-" + version + ".jar", jar));
        ReleasePackage result = inspector.inspect(archive);
        assertFalse(result.legacy());
        assertEquals(ReleasePackageInspector.SCHEMA_VERSION, result.schemaVersion());
        assertEquals("core", result.kind());
        assertEquals(version, result.version());
        assertEquals("lib/aether-" + version + ".jar", result.entryJarPath());
        assertEquals(sha(jar), result.entryJarSha256());
        assertEquals(1, result.declaredPlugins());
        assertEquals(1, result.artifacts().size());
    }

    @Test
    void acceptsLegacyPortableLayoutAndInfersVersion() throws Exception {
        byte[] jar = "legacy-jar".getBytes(StandardCharsets.UTF_8);
        Path archive = zip("legacy.zip", Map.of("aether-evolve-0.0.0.0/lib/aether-0.0.0.0.jar", jar, "aether-evolve-0.0.0.0/RUNNING.md", "x".getBytes(StandardCharsets.UTF_8)));
        ReleasePackage result = inspector.inspect(archive);
        assertTrue(result.legacy());
        assertEquals(0, result.schemaVersion());
        assertEquals("0.0.0.0", result.version());
        assertEquals(sha(jar), result.entryJarSha256());
    }

    @Test
    void rejectsWrongManifestHashTraversalAndNonZip() throws Exception {
        byte[] jar = "bytes".getBytes(StandardCharsets.UTF_8);
        String root = "aether-evolve-1.0.0.0";
        String manifest = "{\"schemaVersion\":1,\"kind\":\"core\",\"version\":\"1.0.0.0\",\"entry\":{\"jar\":\"lib/aether-1.0.0.0.jar\",\"sha256\":\"" + "0".repeat(64) + "\"}}";
        Path badHash = zip("bad-hash.zip", Map.of(root + "/aether-release.json", manifest.getBytes(StandardCharsets.UTF_8), root + "/lib/aether-1.0.0.0.jar", jar));
        ApiException hashError = assertThrows(ApiException.class, () -> inspector.inspect(badHash));
        assertEquals("PACKAGE_INVALID", hashError.code());

        Path traversal = zip("traversal.zip", Map.of("../escape.txt", "x".getBytes(StandardCharsets.UTF_8)));
        assertEquals("PACKAGE_INVALID", assertThrows(ApiException.class, () -> inspector.inspect(traversal)).code());

        Path notZip = temp.resolve("bad.zip");
        Files.writeString(notZip, "not a zip");
        ApiException notZipError = assertThrows(ApiException.class, () -> inspector.inspect(notZip));
        assertEquals(HttpStatus.BAD_REQUEST, notZipError.status());
    }

    @Test
    void recognizesReservedPluginKindButCoreOnlyIsMarked() throws Exception {
        String root = "aether-evolve-1.0.0.0";
        String manifest = "{\"schemaVersion\":1,\"kind\":\"plugin-library\",\"id\":\"official.plugins\",\"version\":\"1.0.0.0\",\"plugins\":[{\"id\":\"x\"},{\"id\":\"y\"}]}";
        Path archive = zip("plugin.zip", Map.of(root + "/aether-release.json", manifest.getBytes(StandardCharsets.UTF_8)));
        ReleasePackage result = inspector.inspect(archive);
        assertEquals("plugin-library", result.kind());
        assertFalse(result.core());
        assertEquals(2, result.declaredPlugins());
    }

    @Test
    void comparesFourPartVersionsNumerically() {
        assertTrue(UpdateManager.compareVersions("0.0.3.1", "0.0.3.0") > 0);
        assertTrue(UpdateManager.compareVersions("0.0.10.0", "0.0.9.99") > 0);
        assertTrue(UpdateManager.compareVersions("0.0.0.0", "0.0.3.0") < 0);
        assertEquals(0, UpdateManager.compareVersions("0.0.3.0", "0.0.3.0"));
    }
}
