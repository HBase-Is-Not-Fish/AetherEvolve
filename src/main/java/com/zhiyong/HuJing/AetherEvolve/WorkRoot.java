package com.zhiyong.HuJing.AetherEvolve;

import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Component
public class WorkRoot {

    private final Path root;

    public WorkRoot(@Value("${aether.work-root:}") String configuredRoot) {
        Path value = configuredRoot == null || configuredRoot.isBlank()
                ? Path.of(System.getProperty("user.dir"))
                : Path.of(configuredRoot);
        this.root = value.toAbsolutePath().normalize();
    }

    public Path path() {
        return root;
    }

    public Path resolve(String value) {
        Path candidate = Path.of(value);
        return (candidate.isAbsolute() ? candidate : root.resolve(candidate)).normalize();
    }
}
