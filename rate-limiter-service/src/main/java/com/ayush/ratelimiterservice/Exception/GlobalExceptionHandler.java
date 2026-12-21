package com.ayush.ratelimiterservice.Exception;

import io.lettuce.core.RedisException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Turns our exceptions into clean HTTP responses.
 * Exceptions thrown inside an interceptor's preHandle also reach this class.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, Object>> onLimitExceeded(RateLimitExceededException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                // Standard header: tells well-behaved clients how many seconds to wait.
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()))
                .body(Map.of(
                        "error", "rate_limit_exceeded",
                        "retryAfterSeconds", e.getRetryAfterSeconds()));
    }

    @ExceptionHandler(RateLimiterUnavailableException.class)
    public ResponseEntity<Map<String, Object>> onLimiterUnavailable(RateLimiterUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "rate_limiter_unavailable"));
    }

    /** Redis failed while serving /admin or /metrics. (The /api path handles Redis errors inside the interceptor.) */
    @ExceptionHandler(RedisException.class)
    public ResponseEntity<Map<String, Object>> onRedisFailure(RedisException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "redis_unavailable"));
    }
}