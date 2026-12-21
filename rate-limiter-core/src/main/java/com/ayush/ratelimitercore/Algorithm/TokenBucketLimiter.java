package com.ayush.ratelimitercore.Algorithm;


import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import io.lettuce.core.api.StatefulRedisConnection;

/**
 * Token bucket: each client has a bucket that holds up to "limit" tokens.
 * Tokens are added at a steady rate, and every request uses one token.
 *
 * Pros: allows short bursts (a full bucket) but keeps a steady average rate.
 *       This is the style used by many real APIs.
 * Cons: slightly harder to explain than a plain counter.
 *
 * The bucket state (tokens + last refill time) lives in a Redis hash.
 * The refill math runs in Lua using Redis's own clock, so different app servers
 * with different clocks cannot disagree.
 */
public class TokenBucketLimiter implements RateLimitAlgorithm {

    private static final String KEY_PREFIX = "rl:tb:";

    private final LuaScriptRunner script;

    public TokenBucketLimiter(StatefulRedisConnection<String, String> connection) {
        this.script = new LuaScriptRunner(connection, "lua/token_bucket.lua");
    }

    @Override
    public RateLimitResult tryAcquire(String clientKey, RateLimitRule rule) {
        // If the rule gives no refill speed, refill "limit" tokens every "windowSeconds".
        double refillPerSecond = rule.refillPerSecond() > 0
                ? rule.refillPerSecond()
                : (double) rule.limit() / rule.windowSeconds();

        var reply = script.run(
                KEY_PREFIX + clientKey,
                String.valueOf(rule.limit()),      // bucket capacity
                String.valueOf(refillPerSecond),   // tokens added per second
                "1");                              // tokens this request costs
        return RateLimitResult.fromScriptReply(reply);
    }

    @Override
    public AlgorithmType type() {
        return AlgorithmType.TOKEN_BUCKET;
    }
}