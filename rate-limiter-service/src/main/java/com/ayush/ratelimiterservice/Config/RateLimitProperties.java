package com.ayush.ratelimiterservice.Config;


import com.ayush.ratelimitercore.Config.AlgorithmType;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed view of the "ratelimit:" section in application.yml.
 * Using a typed class means a typo in the yml fails at startup, not in the middle of a request.
 */
@ConfigurationProperties(prefix = "ratelimit")
public record RateLimitProperties(DefaultRule defaultRule, boolean failOpen, String adminKey) {

    /** The rule applied to clients that have no rule of their own in Redis. */
    public record DefaultRule(AlgorithmType algorithm, int limit, int windowSeconds, double refillPerSecond) {
    }
}