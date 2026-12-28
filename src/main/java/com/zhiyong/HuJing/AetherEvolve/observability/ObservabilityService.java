package com.zhiyong.HuJing.AetherEvolve.observability;

import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.sun.management.OperatingSystemMXBean;
import com.zhiyong.HuJing.AetherEvolve.CoreVersion;
import com.zhiyong.HuJing.AetherEvolve.WorkRoot;
import tools.jackson.databind.ObjectMapper;

/**
 * Lightweight, dependency-free host observations for the Vben overview page.
 *
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
@Service
public class ObservabilityService {
    private static final Logger log = LoggerFactory.getLogger(ObservabilityService.class);
    private static final Pattern LINUX_BLOCK_DEVICE = Pattern.compile("^(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+)$");
    private final WorkRoot workRoot;
    private final ObjectMapper mapper;
    private final OperatingSystemMXBean osBean;
    private final Object sampleLock = new Object();
    private IoSnapshot previousIo;
    private long previousSampleNanos;

    public ObservabilityService(WorkRoot workRoot, ObjectMapper mapper) {
        this.workRoot = workRoot;
        this.mapper = mapper;
        this.osBean = ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean ? bean : null;
    }

    @PostConstruct
    void init() {
        try {
            previousIo = readIoCounters();
            previousSampleNanos = System.nanoTime();
        } catch (Exception exception) {
            log.warn("observability.io.initial.failed reason={}", exception.toString());
        }
    }

    public Map<String, Object> snapshot(String requestedMode) {
        String mode = "pro".equalsIgnoreCase(requestedMode) ? "pro" : "light";
        long nowNanos = System.nanoTime();
        IoSnapshot currentIo;
        IoRates rates;
        synchronized (sampleLock) {
            currentIo = safeReadIo();
            rates = calculateRates(previousIo, previousSampleNanos, currentIo, nowNanos);
            if (currentIo != null) {
                previousIo = currentIo;
                previousSampleNanos = nowNanos;
            }
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("sampledAt", Instant.now().toString());
        response.put("coreVersion", CoreVersion.VERSION);
        Map<String, Object> host = new LinkedHashMap<>();
        host.put("os", System.getProperty("os.name", "unknown"));
        host.put("arch", System.getProperty("os.arch", "unknown"));
        host.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        host.put("workRoot", workRoot.path().toString());
        if (osBean != null) {
            double load = osBean.getCpuLoad();
            double processLoad = osBean.getProcessCpuLoad();
            Map<String, Object> cpu = new LinkedHashMap<>();
            cpu.put("usagePercent", load < 0 ? null : round(load * 100));
            cpu.put("processUsagePercent", processLoad < 0 ? null : round(processLoad * 100));
            double systemLoad = osBean.getSystemLoadAverage();
            cpu.put("loadAverage1m", systemLoad < 0 ? null : round(systemLoad));
            response.put("cpu", cpu);
            long totalMemory = osBean.getTotalMemorySize();
            long freeMemory = osBean.getFreeMemorySize();
            response.put("memory", memory(totalMemory, freeMemory));
        } else {
            response.put("cpu", Map.of("usagePercent", null, "processUsagePercent", null, "loadAverage1m", null));
            response.put("memory", memory(0, 0));
        }
        response.put("disk", disk());
        Map<String, Object> diskIo = new LinkedHashMap<>();
        diskIo.put("available", currentIo != null && currentIo.diskAvailable());
        diskIo.put("readBytesPerSec", rates.diskReadBytesPerSec());
        diskIo.put("writeBytesPerSec", rates.diskWriteBytesPerSec());
        response.put("diskIo", diskIo);
        Map<String, Object> networkIo = new LinkedHashMap<>();
        networkIo.put("available", currentIo != null && currentIo.networkAvailable());
        networkIo.put("receivedBytesPerSec", rates.networkReceivedBytesPerSec());
        networkIo.put("sentBytesPerSec", rates.networkSentBytesPerSec());
        response.put("networkIo", networkIo);
        response.put("tokens", tokenPlaceholder());
        response.put("refresh", Map.of("mode", mode, "intervalMs", "pro".equals(mode) ? 1000 : 5000, "lightIntervalMs", 5000, "proIntervalMs", 1000));
        response.put("host", host);
        return response;
    }

    private Map<String, Object> memory(long total, long free) {
        Map<String, Object> memory = new LinkedHashMap<>();
        long used = Math.max(0, total - free);
        memory.put("totalBytes", total);
        memory.put("usedBytes", used);
        memory.put("freeBytes", Math.max(0, free));
        memory.put("usedPercent", total <= 0 ? null : round(used * 100.0 / total));
        return memory;
    }

    private Map<String, Object> disk() {
        Map<String, Object> disk = new LinkedHashMap<>();
        disk.put("path", workRoot.path().toString());
        try {
            FileStore store = Files.getFileStore(workRoot.path());
            long total = store.getTotalSpace();
            long usable = store.getUsableSpace();
            long used = Math.max(0, total - usable);
            disk.put("totalBytes", total);
            disk.put("usedBytes", used);
            disk.put("usableBytes", usable);
            disk.put("usedPercent", total <= 0 ? null : round(used * 100.0 / total));
            disk.put("fileStore", store.name());
            disk.put("available", true);
        } catch (Exception exception) {
            disk.put("available", false);
            disk.put("error", exception.getClass().getSimpleName());
        }
        return disk;
    }

    private Map<String, Object> tokenPlaceholder() {
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("available", false);
        tokens.put("reason", "模型接入基座已在0.0.4.0落地；持久Token账本与模型路由聚合将在0.0.5.0/0.0.6.0接入此面板");
        tokens.put("totalTokens", 0);
        tokens.put("promptTokens", 0);
        tokens.put("completionTokens", 0);
        tokens.put("requests", 0);
        tokens.put("estimatedCost", null);
        tokens.put("currency", null);
        tokens.put("byModel", new ArrayList<>());
        return tokens;
    }

    private IoSnapshot safeReadIo() {
        try {
            return readIoCounters();
        } catch (Exception exception) {
            log.debug("observability.io.failed reason={}", exception.toString());
            return null;
        }
    }

    private IoSnapshot readIoCounters() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return windowsIo();
        }
        if (os.contains("linux")) {
            return linuxIo();
        }
        return null;
    }

    private IoSnapshot windowsIo() throws Exception {
        String script = "$ErrorActionPreference='SilentlyContinue';"
                + "$d=Get-CimInstance Win32_PerfRawData_PerfDisk_PhysicalDisk -Filter \"Name='_Total'\";"
                + "$n=Get-NetAdapterStatistics;"
                + "[pscustomobject]@{diskRead=[double]$d.DiskReadBytesPersec;diskWrite=[double]$d.DiskWriteBytesPersec;netRx=[double](($n|Measure-Object ReceivedBytes -Sum).Sum);netTx=[double](($n|Measure-Object SentBytes -Sum).Sum)}|ConvertTo-Json -Compress";
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script).redirectErrorStream(true).start();
        String output;
        try (InputStream input = process.getInputStream()) {
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("PowerShell metrics timeout");
            }
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        if (output.isBlank()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> value = mapper.readValue(output, Map.class);
        return new IoSnapshot(nowNumber(value.get("diskRead")), nowNumber(value.get("diskWrite")),
                nowNumber(value.get("netRx")), nowNumber(value.get("netTx")), true, true);
    }

    private IoSnapshot linuxIo() throws Exception {
        Path disk = Path.of("/proc/diskstats");
        Path net = Path.of("/proc/net/dev");
        if (!Files.isReadable(disk) || !Files.isReadable(net)) {
            return null;
        }
        double read = 0;
        double write = 0;
        for (String line : Files.readAllLines(disk)) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length > 9 && LINUX_BLOCK_DEVICE.matcher(fields[2]).matches()) {
                read += Double.parseDouble(fields[5]) * 512.0;
                write += Double.parseDouble(fields[9]) * 512.0;
            }
        }
        double rx = 0;
        double tx = 0;
        List<String> lines = Files.readAllLines(net);
        for (int index = 2; index < lines.size(); index++) {
            String line = lines.get(index);
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = line.substring(0, colon).trim();
            if ("lo".equals(name)) {
                continue;
            }
            String[] fields = line.substring(colon + 1).trim().split("\\s+");
            if (fields.length > 8) {
                rx += Double.parseDouble(fields[0]);
                tx += Double.parseDouble(fields[8]);
            }
        }
        return new IoSnapshot(read, write, rx, tx, true, true);
    }

    private static double nowNumber(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    private static IoRates calculateRates(IoSnapshot previous, long previousNanos, IoSnapshot current, long currentNanos) {
        if (previous == null || current == null || previousNanos <= 0 || currentNanos <= previousNanos) {
            return new IoRates(null, null, null, null);
        }
        double seconds = (currentNanos - previousNanos) / 1_000_000_000.0;
        return new IoRates(
                previous.diskAvailable() && current.diskAvailable() ? round(Math.max(0, current.diskReadBytes() - previous.diskReadBytes()) / seconds) : null,
                previous.diskAvailable() && current.diskAvailable() ? round(Math.max(0, current.diskWriteBytes() - previous.diskWriteBytes()) / seconds) : null,
                previous.networkAvailable() && current.networkAvailable() ? round(Math.max(0, current.networkReceivedBytes() - previous.networkReceivedBytes()) / seconds) : null,
                previous.networkAvailable() && current.networkAvailable() ? round(Math.max(0, current.networkSentBytes() - previous.networkSentBytes()) / seconds) : null);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record IoSnapshot(double diskReadBytes, double diskWriteBytes, double networkReceivedBytes, double networkSentBytes,
                              boolean diskAvailable, boolean networkAvailable) {
    }

    private record IoRates(Double diskReadBytesPerSec, Double diskWriteBytesPerSec, Double networkReceivedBytesPerSec, Double networkSentBytesPerSec) {
    }
}
