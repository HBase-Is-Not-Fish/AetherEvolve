package com.zhiyong.HuJing.AetherEvolve;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Component
public class HostBootInfo {
    private static final Logger log = LoggerFactory.getLogger(HostBootInfo.class);
    private final Long bootTimeMillis;

    public HostBootInfo() {
        this.bootTimeMillis = detect();
    }

    public Long bootTimeMillis() {
        return bootTimeMillis;
    }

    private static Long detect() {
        String os = System.getProperty("os.name", "").toLowerCase();
        try {
            if (os.contains("linux") && Files.isRegularFile(Path.of("/proc/stat"))) {
                for (String line : Files.readAllLines(Path.of("/proc/stat"))) {
                    if (line.startsWith("btime ")) {
                        long seconds = Long.parseLong(line.substring("btime ".length()).trim());
                        return seconds * 1000;
                    }
                }
            } else if (os.contains("win")) {
                Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                        "(Get-CimInstance Win32_OperatingSystem).LastBootUpTime.ToUniversalTime().ToString('o')")
                        .redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!process.waitFor(8, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    log.warn("host.boot.time.detection.timeout");
                    return null;
                }
                if (process.exitValue() == 0 && !output.isBlank()) {
                    String last = output.lines().filter(line -> !line.isBlank()).reduce((first, second) -> second).orElse("");
                    return Instant.parse(last).toEpochMilli();
                }
            }
        } catch (Exception exception) {
            log.warn("host.boot.time.detection.failed reason={}", exception.toString());
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        return null;
    }
}
