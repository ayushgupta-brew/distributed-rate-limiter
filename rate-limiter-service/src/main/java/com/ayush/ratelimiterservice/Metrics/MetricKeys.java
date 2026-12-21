package com.ayush.ratelimiterservice.Metrics;

/**
 * The Redis key names for metrics, in ONE place.
 * MetricsRecorder writes them and MetricsController reads them. If the two ever
 * built key names on their own, a small typo would give you an empty dashboard
 * and no error message.
 *
 * Data model (one "bucket" per minute):
 *   metrics:{minute}:{clientId}   hash  { allowed: n, rejected: n }   counters for one client in one minute
 *   metrics:clients:{minute}      set   of clientIds that sent a request in that minute
 *
 * {minute} = epoch milliseconds divided by 60,000. Both keys expire after 24 hours, so Redis cleans
 * up by itself and the memory use stays bounded.
 */
public final class MetricKeys {

    public static final long MINUTE_MS = 60_000L;
    public static final String FIELD_ALLOWED = "allowed";
    public static final String FIELD_REJECTED = "rejected";

    private MetricKeys() {
        // Only static helpers. Nobody should create an instance.
    }

    /**
     * The current minute bucket.
     * Note: this uses THIS server's clock. The limiters use Redis's clock, but for dashboard counters
     * a small clock difference between servers only moves a few requests into the neighbouring minute.
     */
    public static long currentMinute() {
        return System.currentTimeMillis() / MINUTE_MS;
    }

    public static String counters(long minute, String clientId) {
        return "metrics:" + minute + ":" + clientId;
    }

    public static String clients(long minute) {
        return "metrics:clients:" + minute;
    }
}