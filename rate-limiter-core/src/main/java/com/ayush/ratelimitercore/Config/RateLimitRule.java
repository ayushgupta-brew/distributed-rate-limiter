package com.ayush.ratelimitercore.Config;

import java.util.Objects;

/**
 * The rules that apply to ONE client (API key, user id or IP).
 * It is a record, so it is immutable and safe to share between threads.
 *
 * @param clientId        who this rule belongs to
 * @param algorithm       which strategy to use
 * @param limit           max requests per window (fixed / sliding) or bucket size (token bucket)
 * @param windowSeconds   window length in seconds
 * @param refillPerSecond token bucket only: tokens added per second.
 *                        If 0, the bucket refills "limit" tokens every "windowSeconds".
 */
public record RateLimitRule(
        String clientId,
        AlgorithmType algorithm,
        int limit,
        int windowSeconds,
        double refillPerSecond) {

    /** Compact constructor: bad rules fail here, early, instead of failing later inside Redis. */
    public RateLimitRule {
        Objects.requireNonNull(clientId, "clientId must not be null");
        Objects.requireNonNull(algorithm, "algorithm must not be null");
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than 0");
        }
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("windowSeconds must be greater than 0");
        }
        if (refillPerSecond < 0) {
            throw new IllegalArgumentException("refillPerSecond must not be negative");
        }
    }

    // Small factory methods so callers never pass a confusing list of numbers.

    public static RateLimitRule fixedWindow(String clientId, int limit, int windowSeconds) {
        return new RateLimitRule(clientId, AlgorithmType.FIXED_WINDOW, limit, windowSeconds, 0);
    }

    public static RateLimitRule slidingWindow(String clientId, int limit, int windowSeconds) {
        return new RateLimitRule(clientId, AlgorithmType.SLIDING_WINDOW, limit, windowSeconds, 0);
    }

    public static RateLimitRule tokenBucket(String clientId, int capacity, double refillPerSecond) {
        return new RateLimitRule(clientId, AlgorithmType.TOKEN_BUCKET, capacity, 1, refillPerSecond);
    }
}