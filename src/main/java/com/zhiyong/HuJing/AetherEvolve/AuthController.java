package com.zhiyong.HuJing.AetherEvolve;

import java.util.Map;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest request) {
        if (request == null || request.username() == null || request.password() == null) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "BAD_REQUEST", "需要 username 和 password");
        }
        return authService.login(request.username(), request.password());
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            authService.logout(authorization.substring(7));
        }
        return Map.of("ok", true);
    }

    @PostMapping("/me")
    public Map<String, Object> me() {
        return Map.of("ok", true, "user", Map.of("username", AuthService.DEFAULT_USERNAME, "roles", java.util.List.of("admin"), "permissions", java.util.List.of("*")));
    }

    @GetMapping("/codes")
    public List<String> codes() {
        return List.of("*");
    }
}
