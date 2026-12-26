package com.zhiyong.HuJing.AetherEvolve;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1")
public class ExecController {

    private final ExecService execService;

    public ExecController(ExecService execService) {
        this.execService = execService;
    }

    public record ExecRequest(String script, String workdir, Long timeoutMs) {
    }

    @PostMapping("/exec")
    public Map<String, Object> exec(@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey, @RequestBody ExecRequest request) throws Exception {
        if (request == null) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "BAD_REQUEST", "缺少请求体");
        }
        return execService.execute(idempotencyKey, request.script(), request.workdir(), request.timeoutMs());
    }

    @GetMapping("/operations/{operationId}")
    public Map<String, Object> operation(@PathVariable String operationId) {
        return execService.getOperation(operationId);
    }
}
