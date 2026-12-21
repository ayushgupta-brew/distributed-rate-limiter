package com.ayush.ratelimitercore;


import com.ayush.ratelimitercore.Algorithm.FixedWindowLimiter;
import com.ayush.ratelimitercore.Algorithm.RateLimitResult;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Single-threaded tests: is the fixed window logic itself correct?
 * (Many-threads correctness is tested separately in ConcurrencyTest.)
 */
class FixedWindowLimiterTest extends RedisTestBase {

    private FixedWindowLimiter limiter;

    @BeforeEach
    void createLimiter() {
        limiter = new FixedWindowLimiter(connection);
    }

    @Test
    @DisplayName("allows exactly 'limit' requests, then blocks the next one")
    void allowsUpToLimitThenBlocks() {
        String client = uniqueClientId("fw");
        RateLimitRule rule = RateLimitRule.fixedWindow(client, 3, 60);

        // "remaining" must count down: 2, 1, 0
        for (int i = 0; i < 3; i++) {
            RateLimitResult result = limiter.tryAcquire(client, rule);
            assertTrue(result.allowed(), "request " + (i + 1) + " should be allowed");
            assertEquals(2 - i, result.remaining(), "remaining after request " + (i + 1));
        }

        // The 4th request is over the limit.
        RateLimitResult blocked = limiter.tryAcquire(client, rule);
        assertFalse(blocked.allowed(), "4th request must be blocked");
        assertEquals(0, blocked.remaining());
        // Retry-After must be a sensible number: at least 1 second, never longer than the window.
        assertTrue(blocked.retryAfterSeconds() >= 1 && blocked.retryAfterSeconds() <= 60,
                "retryAfterSeconds was " + blocked.retryAfterSeconds());
    }

    @Test
    @DisplayName("keeps blocking for the rest of the window")
    void keepsBlockingInsideTheWindow() {
        String client = uniqueClientId("fw");
        RateLimitRule rule = RateLimitRule.fixedWindow(client, 1, 60);

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        for (int i = 0; i < 5; i++) {
            assertFalse(limiter.tryAcquire(client, rule).allowed(),
                    "blocked request #" + (i + 1) + " must stay blocked");
        }
    }

    @Test
    @DisplayName("each client has its own counter")
    void clientsAreIndependent() {
        String clientA = uniqueClientId("fw-a");
        String clientB = uniqueClientId("fw-b");

        // Client A uses its single request and is now blocked...
        assertTrue(limiter.tryAcquire(clientA, RateLimitRule.fixedWindow(clientA, 1, 60)).allowed());
        assertFalse(limiter.tryAcquire(clientA, RateLimitRule.fixedWindow(clientA, 1, 60)).allowed());

        // ...but client B must be completely unaffected.
        assertTrue(limiter.tryAcquire(clientB, RateLimitRule.fixedWindow(clientB, 1, 60)).allowed());
    }

    @Test
    @DisplayName("allows requests again after the window expires")
    void allowsAgainAfterWindow() throws InterruptedException {
        String client = uniqueClientId("fw");
        RateLimitRule rule = RateLimitRule.fixedWindow(client, 2, 1);   // 2 requests per 1 second

        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertTrue(limiter.tryAcquire(client, rule).allowed());
        assertFalse(limiter.tryAcquire(client, rule).allowed(), "third request is inside the window");

        // The window is 1s, so wait a bit longer. The extra 0.5s is a safety margin
        // so this test does not fail on a slow machine.
        Thread.sleep(1500);

        RateLimitResult afterWindow = limiter.tryAcquire(client, rule);
        assertTrue(afterWindow.allowed(), "a new window must start with a fresh counter");
        assertEquals(1, afterWindow.remaining());
    }

    @Test
    @DisplayName("rejects invalid rules before they ever reach Redis")
    void rejectsInvalidRules() {
        assertThrows(IllegalArgumentException.class, () -> RateLimitRule.fixedWindow("a", 0, 60));
        assertThrows(IllegalArgumentException.class, () -> RateLimitRule.fixedWindow("a", 10, 0));
    }
}
