package com.ayush.ratelimiterservice.Interceptor;


import com.ayush.ratelimitercore.Algorithm.RateLimitAlgorithm;
import com.ayush.ratelimitercore.Algorithm.RateLimitResult;
import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import com.ayush.ratelimiterservice.Config.RateLimitProperties;
import com.ayush.ratelimiterservice.Exception.RateLimitExceededException;
import com.ayush.ratelimiterservice.Exception.RateLimiterUnavailableException;
import com.ayush.ratelimiterservice.Metrics.MetricsRecorder;
import com.ayush.ratelimiterservice.Rules.RuleStore;
import io.lettuce.core.RedisException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Map;
import java.util.Optional;

/**
 * The doorman. Runs before every /api/** controller method:
 *   1. find out who the client is
 *   2. find that client's rule
 *   3. ask the limiter if the request may pass
 *   4. add the X-RateLimit headers, and reject with 429 if not allowed
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);
    private static final int MAX_API_KEY_LENGTH = 128;

    private final Map<AlgorithmType, RateLimitAlgorithm> limiters;
    private final RuleStore ruleStore;
    private final RateLimitProperties properties;
    private final MetricsRecorder metricsRecorder;

    public RateLimitInterceptor(Map<AlgorithmType, RateLimitAlgorithm> limiters,
                                RuleStore ruleStore,
                                RateLimitProperties properties,
                                MetricsRecorder metricsRecorder) {
        this.limiters = limiters;
        this.ruleStore = ruleStore;
        this.properties = properties;
        this.metricsRecorder = metricsRecorder;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
        ResolvedClient client;
        RateLimitResult result;
        try {
            client = resolveClient(request.getHeader("X-API-Key"), clientIp(request));
            result = limiterFor(client.rule()).tryAcquire(client.id(), client.rule());
        } catch (RedisException redisProblem) {
            // Only Redis problems (timeout, connection lost) are handled here.
            // A real bug, like a missing limiter, is NOT caught: it should fail loudly, not be hidden.
            return handleRedisFailure(response, redisProblem);
        }

        response.setHeader("X-RateLimit-Limit", String.valueOf(client.rule().limit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(result.remaining()));

        // Count the request BEFORE we possibly throw, so rejected requests are counted too.
        // This call never blocks and never throws (see MetricsRecorder).
        metricsRecorder.record(client.id(), client.rule().algorithm(), result.allowed());

        if (!result.allowed()) {
            // The GlobalExceptionHandler turns this into HTTP 429 with a Retry-After header.
            throw new RateLimitExceededException(result.retryAfterSeconds());
        }
        return true;
    }

    /**
     * Decides who the caller is.
     *
     * An API key counts only if a rule is stored for it (a "registered" key). Otherwise anyone could
     * send a new random X-API-Key on every request and get a fresh, unused limit each time.
     * Unknown or missing keys are limited by IP address instead.
     */
    private ResolvedClient resolveClient(String apiKey, String ip) {
        if (apiKey != null && !apiKey.isBlank() && apiKey.length() <= MAX_API_KEY_LENGTH) {
            String keyId = "key:" + apiKey;
            Optional<RateLimitRule> keyRule = ruleStore.find(keyId);
            if (keyRule.isPresent()) {
                return new ResolvedClient(keyId, keyRule.get());
            }
        }
        String ipId = "ip:" + ip;
        RateLimitRule rule = ruleStore.find(ipId).orElseGet(() -> ruleStore.defaultRule(ipId));
        return new ResolvedClient(ipId, rule);
    }

    /**
     * nginx sets X-Real-IP to the real caller address and overwrites any value the caller sent.
     * This is only safe if the service copies are reachable through nginx ONLY.
     * If a client can reach a service directly, it can send any X-Real-IP it likes.
     */
    private String clientIp(HttpServletRequest request) {
        String realIp = request.getHeader("X-Real-IP");
        return (realIp != null && !realIp.isBlank()) ? realIp.trim() : request.getRemoteAddr();
    }

    private RateLimitAlgorithm limiterFor(RateLimitRule rule) {
        RateLimitAlgorithm limiter = limiters.get(rule.algorithm());
        if (limiter == null) {
            throw new IllegalStateException("No limiter registered for " + rule.algorithm());
        }
        return limiter;
    }

    private boolean handleRedisFailure(HttpServletResponse response, RedisException e) {
        // Short message on purpose: during an outage this line runs for every request.
        log.warn("Redis unavailable ({}), failOpen={}", e.getClass().getSimpleName(), properties.failOpen());
        if (properties.failOpen()) {
            metricsRecorder.recordBypassed();                       // so a Redis outage shows up in Prometheus
            response.setHeader("X-RateLimit-Status", "bypassed");   // makes the bypass visible in tests
            return true;
        }
        throw new RateLimiterUnavailableException(e);
    }

    /** The client's identity plus the rule that applies to it. */
    private record ResolvedClient(String id, RateLimitRule rule) {
    }
}