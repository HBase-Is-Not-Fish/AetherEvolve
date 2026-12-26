package com.zhiyong.HuJing.AetherEvolve;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1/files")
public class FileController {

    private static final Logger log = LoggerFactory.getLogger(FileController.class);
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private final WorkRoot workRoot;

    public FileController(WorkRoot workRoot) {
        this.workRoot = workRoot;
    }

    private Path resolve(String value) {
        if (value == null || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PATH", "path 不能为空");
        }
        return workRoot.resolve(value);
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> upload(
            @RequestParam String path,
            @RequestHeader(value = "X-Aether-SHA256", required = false) String expectedSha256,
            @RequestHeader(value = "X-Aether-Size", required = false) Long expectedSize,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request) throws Exception {
        if (expectedSha256 == null || !SHA256.matcher(expectedSha256).matches() || expectedSize == null || expectedSize < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CHECKSUM_HEADER_REQUIRED", "需要 X-Aether-SHA256 和 X-Aether-Size");
        }
        Path target = resolve(path);
        if (Files.isDirectory(target)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PATH", "目标路径是目录");
        }
        String operationId = "op-" + UUID.randomUUID();
        String expected = expectedSha256.toLowerCase();
        if (Files.isRegularFile(target) && Files.size(target) == expectedSize && sha256(target).equals(expected)) {
            return ResponseEntity.ok(uploadResult(path, target, expectedSize, expected, false, operationId, idempotencyKey));
        }
        Path parent = target.getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".aether-upload-", ".tmp");
        String actualSha;
        long actualSize;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            actualSize = 0;
            try (InputStream input = request.getInputStream(); OutputStream output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    output.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    actualSize += read;
                }
                output.flush();
            }
            actualSha = HexFormat.of().formatHex(digest.digest());
            if (actualSize != expectedSize) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SIZE_MISMATCH", "上传长度与实际不一致");
            }
            if (!actualSha.equals(expected)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CHECKSUM_MISMATCH", "上传 SHA-256 校验失败");
            }
            boolean replaced = Files.exists(target);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            log.info("file.upload operationId={} path={} bytes={} sha256={} replaced={}", operationId, target, actualSize, actualSha, replaced);
            return ResponseEntity.ok(uploadResult(path, target, actualSize, actualSha, replaced, operationId, idempotencyKey));
        } catch (RuntimeException exception) {
            Files.deleteIfExists(temporary);
            throw exception;
        } catch (Exception exception) {
            Files.deleteIfExists(temporary);
            throw exception;
        }
    }

    private Map<String, Object> uploadResult(String givenPath, Path target, long bytes, String sha256, boolean replaced, String operationId, String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("path", givenPath);
        body.put("absolutePath", target.toString());
        body.put("bytes", bytes);
        body.put("sha256", sha256);
        body.put("replaced", replaced);
        body.put("operationId", operationId);
        if (idempotencyKey != null) {
            body.put("idempotencyKey", idempotencyKey);
        }
        return body;
    }

    @GetMapping
    public ResponseEntity<Resource> download(@RequestParam String path) throws Exception {
        Path target = resolve(path);
        if (!Files.exists(target)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "文件不存在");
        }
        if (!Files.isRegularFile(target)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PATH", "目标不是普通文件");
        }
        String digest = sha256(target);
        Resource resource = new FileSystemResource(target);
        log.info("file.download path={} bytes={} sha256={}", target, Files.size(target), digest);
        return ResponseEntity.ok()
                .contentLength(Files.size(target))
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Aether-SHA256", digest)
                .header(HttpHeaders.ETAG, "\"sha256:" + digest + "\"")
                .body(resource);
    }

    private String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
