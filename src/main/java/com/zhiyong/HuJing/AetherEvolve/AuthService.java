package com.zhiyong.HuJing.AetherEvolve;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
@Service
public class AuthService {

    public static final String DEFAULT_USERNAME = "AetherEvolve";
    public static final String DEFAULT_PASSWORD = "123456";
    private static final long TOKEN_TTL_SECONDS = 86400;
    private final Map<String, Instant> tokens = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public Map<String, Object> login(String username, String password) {
        if (!DEFAULT_USERNAME.equals(username) || !DEFAULT_PASSWORD.equals(password)) {
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "用户名或密码错误");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        tokens.put(token, Instant.now().plusSeconds(TOKEN_TTL_SECONDS));
        return Map.of(
                "ok", true,
                "accessToken", token,
                "tokenType", "Bearer",
                "expiresIn", TOKEN_TTL_SECONDS,
                "user", Map.of("username", DEFAULT_USERNAME, "roles", java.util.List.of("admin"), "permissions", java.util.List.of("*")));
    }

    public boolean isValid(String token) {
        Instant expiry = tokens.get(token);
        if (expiry == null) {
            return false;
        }
        if (expiry.isBefore(Instant.now())) {
            tokens.remove(token);
            return false;
        }
        return true;
    }

    public void logout(String token) {
        if (token != null) {
            tokens.remove(token);
        }
    }

    public String passwordHashForTest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
