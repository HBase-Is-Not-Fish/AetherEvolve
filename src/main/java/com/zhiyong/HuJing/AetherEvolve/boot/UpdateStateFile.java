package com.zhiyong.HuJing.AetherEvolve.boot;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Properties;

/**
 * Shared, dependency-free update pointer format for the Spring application and the tiny supervisor jar.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
public final class UpdateStateFile {
    public static final String FILE_NAME = "state.properties";
    private static final String LOCK_NAME = "state.lock";

    private UpdateStateFile() {
    }

    public record Entry(String version, String path, String sha256) {
    }

    public record State(Entry active, Entry previous, Entry lastFailed, String lastFailedReason, String updatedAt) {
    }

    public static State load(Path updateRoot) {
        Path file = updateRoot.resolve(FILE_NAME);
        Properties properties = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream input = Files.newInputStream(file)) {
                properties.load(input);
            } catch (Exception exception) {
                return new State(null, null, null, "state-read-failed: " + exception.getClass().getSimpleName(), null);
            }
        }
        return new State(readEntry(properties, "active"), readEntry(properties, "previous"),
                readEntry(properties, "lastFailed"), properties.getProperty("lastFailed.reason"), properties.getProperty("updatedAt"));
    }

    private static Entry readEntry(Properties properties, String prefix) {
        String version = properties.getProperty(prefix + ".version");
        if (version == null || version.isBlank()) {
            return null;
        }
        return new Entry(version, properties.getProperty(prefix + ".path"), properties.getProperty(prefix + ".sha256"));
    }

    public static synchronized void save(Path updateRoot, State state) {
        try {
            Files.createDirectories(updateRoot);
            try (FileChannel channel = FileChannel.open(updateRoot.resolve(LOCK_NAME), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                Properties properties = new Properties();
                properties.setProperty("schemaVersion", "1");
                properties.setProperty("updatedAt", state.updatedAt() == null ? Instant.now().toString() : state.updatedAt());
                writeEntry(properties, "active", state.active());
                writeEntry(properties, "previous", state.previous());
                writeEntry(properties, "lastFailed", state.lastFailed());
                if (state.lastFailedReason() != null) {
                    properties.setProperty("lastFailed.reason", state.lastFailedReason());
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                properties.store(output, "AetherEvolve update state - atomic pointer; keep this file for supervisor rollback");
                Path temporary = updateRoot.resolve(FILE_NAME + ".tmp-" + ProcessHandle.current().pid());
                try (OutputStream stream = Files.newOutputStream(temporary, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                    stream.write(output.toByteArray());
                }
                try {
                    Files.move(temporary, updateRoot.resolve(FILE_NAME), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(temporary, updateRoot.resolve(FILE_NAME), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot write update state under " + updateRoot + ": " + exception.getMessage(), exception);
        }
    }

    private static void writeEntry(Properties properties, String prefix, Entry entry) {
        if (entry == null) {
            return;
        }
        if (entry.version() != null) {
            properties.setProperty(prefix + ".version", entry.version());
        }
        if (entry.path() != null) {
            properties.setProperty(prefix + ".path", entry.path());
        }
        if (entry.sha256() != null) {
            properties.setProperty(prefix + ".sha256", entry.sha256());
        }
    }

    public static boolean valid(Entry entry) {
        if (entry == null || entry.version() == null || entry.path() == null || entry.sha256() == null) {
            return false;
        }
        try {
            Path path = Path.of(entry.path());
            return Files.isRegularFile(path) && entry.sha256().equalsIgnoreCase(sha256(path));
        } catch (Exception exception) {
            return false;
        }
    }

    public static String sha256(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot hash " + path + ": " + exception.getMessage(), exception);
        }
    }
}
