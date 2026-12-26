package com.zhiyong.HuJing.AetherEvolve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1/user")
public class UserInfoController {

    @GetMapping("/info")
    public Map<String, Object> info() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", 0);
        body.put("username", AuthService.DEFAULT_USERNAME);
        body.put("realName", AuthService.DEFAULT_USERNAME);
        body.put("homePath", "/workspace");
        body.put("roles", List.of("admin"));
        return body;
    }
}
