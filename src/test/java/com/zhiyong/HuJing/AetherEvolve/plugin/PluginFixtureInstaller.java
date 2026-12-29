package com.zhiyong.HuJing.AetherEvolve.plugin;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.ObjectMapper;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
final class PluginFixtureInstaller {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private PluginFixtureInstaller() {
    }

    static Map<String, Object> echoSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("prefix", Map.of("type", "string", "default", "echo:"));
        properties.put("mode", Map.of("type", "string", "enum", List.of("normal", "slow", "throw", "fail-start"), "default", "normal"));
        properties.put("delayMs", Map.of("type", "integer", "minimum", 0, "maximum", 60000, "default", 2000));
        return Map.of("type", "object", "properties", properties);
    }

    static Path install(Path workRoot, String id, String version, Class<?> pluginClass, Map<String, Object> configSchema, List<String> required, List<String> optional) throws Exception {
        return installWithSlots(workRoot, id, version, pluginClass, List.of("ToolProvider"), configSchema, required, optional);
    }

    static Path installModelProvider(Path workRoot, String id, String version, Class<?> pluginClass) throws Exception {
        return installWithSlots(workRoot, id, version, pluginClass, List.of("ModelProvider"), Map.of("type", "object"), List.of(), List.of());
    }

    static Path installPricingPolicy(Path workRoot, String id, String version, Class<?> pluginClass) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("mode", Map.of("type", "string", "enum", List.of("normal", "throw", "slow"), "default", "normal"));
        properties.put("currency", Map.of("type", "string", "default", ""));
        properties.put("promptPerMillion", Map.of("type", "number", "minimum", 0, "default", 2.0));
        properties.put("completionPerMillion", Map.of("type", "number", "minimum", 0, "default", 6.0));
        return installWithSlots(workRoot, id, version, pluginClass, List.of("PricingPolicy"),
                Map.of("type", "object", "properties", properties), List.of(), List.of());
    }

    static Path installModelRouter(Path workRoot, String id, String version, Class<?> pluginClass) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("mode", Map.of("type", "string", "enum", List.of("normal", "throw", "slow", "invalid", "null", "echo"), "default", "normal"));
        properties.put("targetProviderId", Map.of("type", "string", "default", ""));
        properties.put("targetModel", Map.of("type", "string", "default", ""));
        properties.put("reason", Map.of("type", "string", "default", "fixture router chose target"));
        return installWithSlots(workRoot, id, version, pluginClass, List.of("ModelRouter"),
                Map.of("type", "object", "properties", properties), List.of(), List.of());
    }

    private static Path installWithSlots(Path workRoot, String id, String version, Class<?> pluginClass, List<String> slots, Map<String, Object> configSchema, List<String> required, List<String> optional) throws Exception {
        Path versionDir = workRoot.resolve("plugins").resolve(id).resolve(version);
        Path lib = versionDir.resolve("lib");
        Files.createDirectories(lib);
        Path jar = lib.resolve("plugin.jar");
        String packagePath = pluginClass.getPackageName().replace('.', '/');
        Path classesRoot = Path.of(pluginClass.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve(packagePath);
        try (OutputStream output = Files.newOutputStream(jar); JarOutputStream jarOutput = new JarOutputStream(output)) {
            try (var stream = Files.walk(packageDir)) {
                for (Path file : stream.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                    String name = classesRoot.relativize(file).toString().replace('\\', '/');
                    jarOutput.putNextEntry(new JarEntry(name));
                    jarOutput.write(Files.readAllBytes(file));
                    jarOutput.closeEntry();
                }
            }
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "in-process");
        entry.put("mainClass", pluginClass.getName());
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("manifestVersion", 1);
        manifest.put("id", id);
        manifest.put("name", "Fixture " + id);
        manifest.put("version", version);
        manifest.put("apiVersion", "0.1");
        manifest.put("coreRange", ">=0.0.1 <0.1.0");
        manifest.put("entrypoints", Map.of("java", entry));
        manifest.put("slots", slots);
        manifest.put("configSchema", configSchema);
        manifest.put("license", "Apache-2.0");
        if ((required != null && !required.isEmpty()) || (optional != null && !optional.isEmpty())) {
            Map<String, Object> deps = new LinkedHashMap<>();
            if (required != null) {
                deps.put("required", required);
            }
            if (optional != null) {
                deps.put("optional", optional);
            }
            manifest.put("dependencies", deps);
        }
        Files.writeString(versionDir.resolve("taiyan-plugin.json"), MAPPER.writeValueAsString(manifest), StandardCharsets.UTF_8);
        return versionDir;
    }

    static Path installRaw(Path workRoot, String id, String version, String manifestJson, String className) throws Exception {
        Path versionDir = workRoot.resolve("plugins").resolve(id).resolve(version);
        Files.createDirectories(versionDir.resolve("lib"));
        Files.writeString(versionDir.resolve("taiyan-plugin.json"), manifestJson, StandardCharsets.UTF_8);
        if (className != null) {
            Path classesRoot = Path.of("target", "test-classes");
            Path classFile = classesRoot.resolve(className.replace('.', '/') + ".class");
            if (Files.isRegularFile(classFile)) {
                try (OutputStream output = Files.newOutputStream(versionDir.resolve("lib/raw.jar")); JarOutputStream jarOutput = new JarOutputStream(output)) {
                    jarOutput.putNextEntry(new JarEntry(className.replace('.', '/') + ".class"));
                    jarOutput.write(Files.readAllBytes(classFile));
                    jarOutput.closeEntry();
                }
            }
        }
        return versionDir;
    }

    static Path installSharedLibPlugin(Path workRoot, String id, String version, String tag, String toolName) throws Exception {
        Path temp = Files.createTempDirectory(workRoot, ".fixture-compile-");
        Path sources = temp.resolve("src");
        Path classes = temp.resolve("classes");
        Files.createDirectories(sources.resolve("fixture/shared"));
        Files.createDirectories(sources.resolve("com/example/shared"));
        Files.createDirectories(classes);
        Files.writeString(sources.resolve("fixture/shared/SharedPlugin.java"), """
                package fixture.shared;
                import java.util.Map;
                import com.zhiyong.HuJing.AetherEvolve.plugin.api.*;
                public class SharedPlugin implements TaiyanPlugin {
                    public void start(PluginContext context) {
                        context.register(new ToolProvider() {
                            public ToolDescriptor descriptor() {
                                return new ToolDescriptor("%s", "shared helper fixture", Map.of("type", "object"), ToolKind.read, 5000, 15000, true);
                            }
                            public ToolResult invoke(ToolInvocation invocation, CancellationToken cancellation) {
                                return ToolResult.succeeded(Map.of("tag", com.example.shared.Tag.value(), "version", context.pluginVersion()));
                            }
                        });
                    }
                    public void stop() {}
                }
                """.formatted(toolName), StandardCharsets.UTF_8);
        Files.writeString(sources.resolve("com/example/shared/Tag.java"),
                "package com.example.shared; public class Tag { public static String value() { return \"" + tag + "\"; } }",
                StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("JDK compiler is not available");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path apiPath = Path.of(TaiyanPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(List.of(
                    sources.resolve("fixture/shared/SharedPlugin.java"), sources.resolve("com/example/shared/Tag.java")));
            boolean ok = compiler.getTask(null, fileManager, diagnostics, List.of("-classpath", apiPath.toString(), "-d", classes.toString(), "--release", "25"), null, units).call();
            if (!ok) {
                throw new IllegalStateException("fixture compilation failed: " + diagnostics.getDiagnostics());
            }
        }
        Path versionDir = workRoot.resolve("plugins").resolve(id).resolve(version);
        Files.createDirectories(versionDir.resolve("lib"));
        try (OutputStream output = Files.newOutputStream(versionDir.resolve("lib/plugin.jar")); JarOutputStream jarOutput = new JarOutputStream(output)) {
            try (var stream = Files.walk(classes)) {
                for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                    jarOutput.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                    jarOutput.write(Files.readAllBytes(file));
                    jarOutput.closeEntry();
                }
            }
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "in-process");
        entry.put("mainClass", "fixture.shared.SharedPlugin");
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("manifestVersion", 1);
        manifest.put("id", id);
        manifest.put("name", "Shared fixture " + id);
        manifest.put("version", version);
        manifest.put("apiVersion", "0.1");
        manifest.put("coreRange", ">=0.0.1 <0.1.0");
        manifest.put("entrypoints", Map.of("java", entry));
        manifest.put("slots", List.of("ToolProvider"));
        manifest.put("configSchema", Map.of("type", "object"));
        manifest.put("license", "Apache-2.0");
        Files.writeString(versionDir.resolve("taiyan-plugin.json"), MAPPER.writeValueAsString(manifest), StandardCharsets.UTF_8);
        return versionDir;
    }
}
