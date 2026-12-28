package com.zhiyong.HuJing.AetherEvolve.update;

import java.util.List;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
public record ReleasePackage(
        String archiveSha256,
        long archiveBytes,
        boolean legacy,
        int schemaVersion,
        String kind,
        String id,
        String version,
        String title,
        String rootDirectory,
        String entryJarPath,
        String entryJarSha256,
        long entryJarBytes,
        List<Artifact> artifacts,
        String minUpdaterVersion,
        String sourceTag,
        String sourceCommit,
        int declaredPlugins) {

    public record Artifact(String path, String role, String sha256, long bytes) {
    }

    public boolean core() {
        return "core".equals(kind);
    }
}
