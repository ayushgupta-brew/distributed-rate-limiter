package com.ayush.ratelimitercore.Algorithm;


import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import io.lettuce.core.api.StatefulRedisConnection;

import java.util.UUID;

/**
 * Sliding window log: stores the time of every allowed request in a Redis sorted set,
 * and counts only the entries from the last "windowSeconds".
 *
 * Pros: the most accurate. No burst at window edges.
 * Cons: uses memory for every request (up to "limit" entries per client).
 *       Fine for limits like 100/min, costly for limits like 1,000,000/hour.
 */
public class SlidingWindowLimiter implements RateLimitAlgorithm {

    private static final String KEY_PREFIX = "rl:sw:";

    private final LuaScriptRunner script;

    public SlidingWindowLimiter(StatefulRedisConnection<String, String> connection) {
        this.script = new LuaScriptRunner(connection, "lua/sliding_window.lua");
    }

    @Override
    public RateLimitResult tryAcquire(String clientKey, RateLimitRule rule) {
        // A sorted set cannot hold two identical members. If two requests arrived in the same
        // millisecond with the same member text, one would overwrite the other and we would
        // under-count. A random UUID makes every request unique.
        String uniqueRequestId = UUID.randomUUID().toString();

        var reply = script.run(
                KEY_PREFIX + clientKey,
                String.valueOf(rule.limit()),
                String.valueOf(rule.windowSeconds()),
                uniqueRequestId);
        return RateLimitResult.fromScriptReply(reply);
    }

    @Override
    public AlgorithmType type() {
        return AlgorithmType.SLIDING_WINDOW;
    }
}