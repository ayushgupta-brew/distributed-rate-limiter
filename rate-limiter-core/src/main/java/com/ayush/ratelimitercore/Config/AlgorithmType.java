package com.ayush.ratelimitercore.Config;

/**
 * The rate limiting strategies this library supports.
 * The service picks one per client through {@link RateLimitRule}.
 */
public enum AlgorithmType {

    /** One counter that resets after a fixed time. Cheapest, but allows a 2x burst at the window edge. */
    FIXED_WINDOW,

    /** A bucket of tokens that refills steadily. Allows short bursts, keeps a steady average. */
    TOKEN_BUCKET,

    /** Stores the time of every request. Most accurate, but uses the most memory. */
    SLIDING_WINDOW
}