package com.ayush.ratelimitercore;


import com.ayush.ratelimitercore.Algorithm.RateLimitResult;
import com.ayush.ratelimitercore.Algorithm.TokenBucketLimiter;
import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Single-threaded tests for the token bucket: burst, blocking, refill over time, capacity cap.
 *
 * Tests that depend on time use slow refill rates and wide margins, so they stay stable
 * even when the machine is busy.
 */
class TokenBucketLimiterTest extends RedisTestBase {

    private TokenBucketLimiter limiter;

    @BeforeEach
    void createLimiter() {
        limiter = new TokenBucketLimiter(connection);
    }

    @Test
    @DisplayName("a new client starts with a full bucket, so it can burst up to the capacity")
    void allowsBurstUpToCapacity() {
        String client = uniqueClientId("tb");
        // Capacity 5, refill 0.1 token per second (1 token every 10 seconds).
        // Refill is so slow that it cannot affect the few milliseconds this test takes.
        RateLimitRule rule = RateLimitRule.tokenBucket(client, 5, 0.1);

        for (int i = 0; i < 5; i++) {
            RateLimitResult result = limiter.tryAcquire(client, rule);
            assertTrue(result.allowed(), "burst request " + (i + 1) + " should be allowed");
            assertEquals(4 - i, result.remaining(), "tokens left after request " + (i + 1));
        }

        RateLimitResult blocked = limiter.tryAcquire(client, rule);
        assertFalse(blocked.allowed(), "the bucket is empty, request 6 must be blocked");
    }

    @Test
    @DisplayName("a blocked request is told how long to wait")
    void blockedRequestGetsRetryAfter() {
        String client = uniqueClientId("tb");
        RateLimitRule rule = RateLimitRule.tokenBucket(client, 1, 0.1);   // 1 token per 10 seconds

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        RateLimitResult blocked = limiter.tryAcquire(client, rule);

        assertFalse(blocked.allowed());
        // Needs about 1 token at 0.1 token/s = about 10 seconds. A little refill may already
        // have happened, so we accept 9 or 10.
        assertTrue(blocked.retryAfterSeconds() >= 9 && blocked.retryAfterSeconds() <= 10,
                "retryAfterSeconds was " + blocked.retryAfterSeconds());
    }

    @Test
    @DisplayName("tokens come back over time")
    void refillsOverTime() throws InterruptedException {
        String client = uniqueClientId("tb");
        RateLimitRule rule = RateLimitRule.tokenBucket(client, 2, 1.0);   // refill 1 token per second

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertFalse(limiter.tryAcquire(client, rule).allowed(), "bucket is empty");

        // After 1.2s about 1.2 tokens are back: enough for exactly ONE request.
        // (Needs >= 1.0s to pass, and < 2.0s to still block the second one: wide margins both ways.)
        Thread.sleep(1200);

        assertTrue(limiter.tryAcquire(client, rule).allowed(), "one token has refilled");
        assertFalse(limiter.tryAcquire(client, rule).allowed(), "but only one");
    }

    @Test
    @DisplayName("the bucket never holds more than its capacity, however long the client waits")
    void neverExceedsCapacity() throws InterruptedException {
        String client = uniqueClientId("tb");
        RateLimitRule rule = RateLimitRule.tokenBucket(client, 2, 5.0);   // refill 5 tokens per second

        // Empty the bucket.
        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertTrue(limiter.tryAcquire(client, rule).allowed());

        // 1 second of waiting would refill 5 tokens, but the bucket only holds 2.
        Thread.sleep(1000);

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertFalse(limiter.tryAcquire(client, rule).allowed(),
                "a third request means the bucket grew past its capacity");
    }

    @Test
    @DisplayName("refill speed is worked out from limit and window when the rule gives none")
    void derivesRefillFromWindow() {
        String client = uniqueClientId("tb");
        // refillPerSecond = 0 means: refill 'limit' tokens per 'windowSeconds'.
        // Here 2 tokens per 100 seconds = 0.02 tokens per second.
        RateLimitRule rule = new RateLimitRule(client, AlgorithmType.TOKEN_BUCKET, 2, 100, 0);

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertTrue(limiter.tryAcquire(client, rule).allowed());
        RateLimitResult blocked = limiter.tryAcquire(client, rule);

        assertFalse(blocked.allowed());
        // 1 token at 0.02 per second = about 50 seconds.
        assertTrue(blocked.retryAfterSeconds() >= 49 && blocked.retryAfterSeconds() <= 50,
                "retryAfterSeconds was " + blocked.retryAfterSeconds());
    }

    @Test
    @DisplayName("each client has its own bucket")
    void clientsAreIndependent() {
        String clientA = uniqueClientId("tb-a");
        String clientB = uniqueClientId("tb-b");

        assertTrue(limiter.tryAcquire(clientA, RateLimitRule.tokenBucket(clientA, 1, 0.1)).allowed());
        assertFalse(limiter.tryAcquire(clientA, RateLimitRule.tokenBucket(clientA, 1, 0.1)).allowed());

        assertTrue(limiter.tryAcquire(clientB, RateLimitRule.tokenBucket(clientB, 1, 0.1)).allowed());
    }

    @Test
    @DisplayName("rejects a negative refill rate")
    void rejectsInvalidRule() {
        assertThrows(IllegalArgumentException.class, () -> RateLimitRule.tokenBucket("a", 5, -1));
    }
}
