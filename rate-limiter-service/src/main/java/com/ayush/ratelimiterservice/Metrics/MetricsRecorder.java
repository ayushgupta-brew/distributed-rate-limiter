package com.ayush.ratelimiterservice.Metrics;


import com.ayush.ratelimitercore.Config.AlgorithmType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Counts allowed and rejected requests. Two separate destinations, for two separate readers:
 *
 *   1. Redis    : totals for the WHOLE system (all 3 service copies add into the same counters).
 *                 The dashboard and the AI analyzer read these.
 *   2. Micrometer: totals for THIS copy only, exposed at /actuator/prometheus for Prometheus/Grafana.
 *                 Tagged by result and algorithm only. Never tag by client: thousands of clients
 *                 would create thousands of time series and overload Prometheus.
 *
 * Rule for this class: metrics must NEVER slow down or break a request.
 * So the Redis writes are "fire and forget" (async, we do not wait for the reply), and every
 * failure is swallowed. The price: if Redis hiccups, a few counts can be lost. That is fine for a
 * dashboard. It would NOT be fine for the limiter itself, which is why the limiter waits for its answer.
 */
@Component
public class MetricsRecorder {

    private static final Logger log = LoggerFactory.getLogger(MetricsRecorder.class);
    private static final long TTL_SECONDS = Duration.ofHours(24).toSeconds();

    private final RedisAsyncCommands<String, String> redis;
    private final MeterRegistry meterRegistry;

    public MetricsRecorder(StatefulRedisConnection<String, String> connection, MeterRegistry meterRegistry) {
        // async() shares the same connection as the limiters. Lettuce sends the commands over it in order.
        this.redis = connection.async();
        this.meterRegistry = meterRegistry;
    }

    /** Called by the interceptor once for every limited request, allowed or rejected. */
    public void record(String clientId, AlgorithmType algorithm, boolean allowed) {
        String result = allowed ? MetricKeys.FIELD_ALLOWED : MetricKeys.FIELD_REJECTED;

        // Prometheus counter for this copy. Micrometer caches the meter, so this lookup is cheap.
        meterRegistry.counter("ratelimiter.requests", "result", result, "algorithm", algorithm.name()).increment();

        try {
            long minute = MetricKeys.currentMinute();
            String counterKey = MetricKeys.counters(minute, clientId);
            String clientsKey = MetricKeys.clients(minute);

            // HINCRBY is atomic inside Redis, so 3 copies counting the same client at the same time
            // never lose an update. The same idea as the limiter, on a smaller scale.
            redis.hincrby(counterKey, result, 1).whenComplete(this::logFailure);
            redis.expire(counterKey, TTL_SECONDS).whenComplete(this::logFailure);

            // Remember WHICH clients were active this minute, so the dashboard can list them
            // without scanning every key in Redis (SCAN/KEYS are slow on big databases).
            redis.sadd(clientsKey, clientId).whenComplete(this::logFailure);
            redis.expire(clientsKey, TTL_SECONDS).whenComplete(this::logFailure);
        } catch (RuntimeException e) {
            log.debug("Could not record metrics: {}", e.toString());
        }
    }

    /** Called when Redis was down and the request was let through (fail-open). */
    public void recordBypassed() {
        meterRegistry.counter("ratelimiter.bypassed").increment();
    }

    /** Runs when an async Redis command finishes. We only care about failures, and only at debug level. */
    private void logFailure(Object ignoredResult, Throwable error) {
        if (error != null) {
            // Debug on purpose: during a Redis outage this would otherwise print 4 lines per request.
            log.debug("Metrics write failed: {}", error.toString());
        }
    }
}