package com.ayush.ratelimitercore.Algorithm;


import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import io.lettuce.core.api.StatefulRedisConnection;

/**
 * Fixed window counter: one counter per client, and the counter expires after the window.
 *
 * Pros: very cheap (one small key per client), easy to understand.
 * Cons: a client can send "limit" requests at the end of one window and "limit" more at the
 *       start of the next, so up to 2x the limit in a short time. Know this for interviews.
 *
 * The window starts at the client's FIRST request (the key's TTL), not at a clock boundary.
 */
public class FixedWindowLimiter implements RateLimitAlgorithm {

    // Prefix keeps our keys apart from other data in Redis ("rl" = rate limit, "fw" = fixed window).
    private static final String KEY_PREFIX = "rl:fw:";

    private final LuaScriptRunner script;

    public FixedWindowLimiter(StatefulRedisConnection<String, String> connection) {
        this.script = new LuaScriptRunner(connection, "lua/fixed_window.lua");
    }

    @Override
    public RateLimitResult tryAcquire(String clientKey, RateLimitRule rule) {
        // Everything (count, expire, decide) happens inside the Lua script, in one atomic step.
        var reply = script.run(
                KEY_PREFIX + clientKey,
                String.valueOf(rule.limit()),
                String.valueOf(rule.windowSeconds()));
        return RateLimitResult.fromScriptReply(reply);
    }

    @Override
    public AlgorithmType type() {
        return AlgorithmType.FIXED_WINDOW;
    }
}