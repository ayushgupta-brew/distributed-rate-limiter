package com.ayush.ratelimitercore.Algorithm;

import java.util.List;

/**
 * The answer to "can this request pass?".
 *
 * @param allowed           true = let the request through, false = reject with HTTP 429
 * @param remaining         how many more requests this client can make right now
 * @param retryAfterSeconds when rejected: seconds the client should wait (goes into the Retry-After header)
 */
public record RateLimitResult(boolean allowed, long remaining, long retryAfterSeconds) {

    /**
     * Every Lua script returns exactly three numbers: {allowed (1 or 0), remaining, retryAfterSeconds}.
     * This method turns that raw Redis reply into a typed object.
     * Redis sends Lua numbers back as Long, so we read them through Number to stay safe.
     */
    public static RateLimitResult fromScriptReply(List<?> reply) {
        if (reply == null || reply.size() < 3) {
            throw new IllegalStateException("Unexpected reply from Lua script: " + reply);
        }
        return new RateLimitResult(
                ((Number) reply.get(0)).longValue() == 1L,
                ((Number) reply.get(1)).longValue(),
                ((Number) reply.get(2)).longValue());
    }
}