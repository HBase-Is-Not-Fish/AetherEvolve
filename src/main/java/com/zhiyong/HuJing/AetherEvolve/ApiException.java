package com.zhiyong.HuJing.AetherEvolve;

import org.springframework.http.HttpStatus;

/**
 * @Author 虎鲸不是鱼
 * @Date 2026-12-26
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final boolean retryable;

    public ApiException(HttpStatus status, String code, String message, boolean retryable) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
    }

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, false);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}
