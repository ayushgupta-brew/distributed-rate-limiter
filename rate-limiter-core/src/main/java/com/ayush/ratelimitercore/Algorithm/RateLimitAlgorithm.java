package com.ayush.ratelimitercore.Algorithm;

import com.ayush.ratelimitercore.Algorithm.RateLimitResult;

import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;

/**
 * The one shape every algorithm follows.
 * The Spring service only knows this interface, so adding a new algorithm
 * never requires changing the interceptor.
 *
 * Implementations MUST be thread-safe: one instance serves every request thread.
 */
public interface RateLimitAlgorithm {

    /**
     * Checks AND records one request in a single atomic step inside Redis.
     *
     * @param clientKey who is calling (API key, user id or IP)
     * @param rule      the limits that apply to this client
     * @return the decision, never null
     */
    RateLimitResult tryAcquire(String clientKey, RateLimitRule rule);

    /** Which strategy this class implements. The service uses it to pick the right limiter. */
    AlgorithmType type();
}