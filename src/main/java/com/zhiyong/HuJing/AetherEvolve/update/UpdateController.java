package com.zhiyong.HuJing.AetherEvolve.update;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.zhiyong.HuJing.AetherEvolve.ApiException;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-27
 */
@RestController
@RequestMapping("/api/v1/updates")
public class UpdateController {
    private final UpdateManager updates;
    private final GitHubReleaseService githubReleases;

    public UpdateController(UpdateManager updates, GitHubReleaseService githubReleases) {
        this.updates = updates;
        this.githubReleases = githubReleases;
    }

    public record DownloadRequest(String url, String sha256, Boolean activate) {
    }

    public record ActivateRequest(String version, String sha256, Boolean autoRestart) {
    }

    public record RollbackRequest(Boolean autoRestart) {
    }

    @GetMapping
    public Map<String, Object> status() {
        Map<String, Object> result = updates.status();
        result.put("githubRepository", githubReleases.repository());
        result.put("githubReleasesUrl", githubReleases.htmlUrl());
        return result;
    }

    @GetMapping("/github/releases")
    public Map<String, Object> githubReleases(@RequestParam(value = "refresh", required = false, defaultValue = "false") boolean refresh) {
        return githubReleases.discover(refresh);
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "sha256", required = false) String sha256,
                                      @RequestParam(value = "activate", required = false, defaultValue = "true") boolean activate) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_FILE_REQUIRED", "请选择要上传的 .zip 更新包");
        }
        String name = file.getOriginalFilename();
        if (name != null && !name.toLowerCase().endsWith(".zip")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PACKAGE_INVALID", "自更新包只接受.zip格式；.tar.gz继续作为人工便携包");
        }
        try {
            return updates.installUpload(file.getInputStream(), name, sha256, activate);
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_READ_FAILED", "读取上传包失败: " + exception.getMessage());
        }
    }

    @PostMapping("/download")
    public Map<String, Object> download(@RequestBody DownloadRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_URL_INVALID", "request不能为空");
        }
        return updates.installDownload(request.url(), request.sha256(), request.activate() == null || request.activate());
    }

    @PostMapping("/activate")
    public Map<String, Object> activate(@RequestBody ActivateRequest request) {
        if (request == null || request.version() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UPDATE_VERSION_INVALID", "version不能为空");
        }
        return updates.activate(request.version(), request.sha256(), request.autoRestart());
    }

    @PostMapping("/rollback")
    public Map<String, Object> rollback(@RequestBody(required = false) RollbackRequest request) {
        return updates.rollback(request == null ? null : request.autoRestart());
    }
}
