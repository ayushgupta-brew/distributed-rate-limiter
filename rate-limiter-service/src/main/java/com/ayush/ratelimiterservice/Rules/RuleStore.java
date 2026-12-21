package com.ayush.ratelimiterservice.Rules;

import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import com.ayush.ratelimiterservice.Config.RateLimitProperties;
import io.lettuce.core.api.StatefulRedisConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * Finds the rule for a client.
 * Per-client rules are Redis hashes named "rule:{clientId}" with the fields
 * algorithm, limit, windowSeconds, refillPerSecond. AdminController writes them through save() and delete() below,
 * so the storage format lives in this one class.
 * A client with no stored rule gets the default rule from application.yml.
 */
@Component
public class RuleStore {

    private static final Logger log = LoggerFactory.getLogger(RuleStore.class);
    private static final String RULE_KEY_PREFIX = "rule:";

    private final StatefulRedisConnection<String, String> connection;
    private final RateLimitProperties properties;

    public RuleStore(StatefulRedisConnection<String, String> connection, RateLimitProperties properties) {
        this.connection = connection;
        this.properties = properties;
        // Build the default rule once at startup: a wrong default in application.yml
        // (for example limit: 0) stops the app now instead of failing on the first request.
        defaultRule("startup-check");
    }

    /** The stored rule for this client, or empty if the client has none. */
    public Optional<RateLimitRule> find(String clientId) {
        Map<String, String> fields = connection.sync().hgetall(RULE_KEY_PREFIX + clientId);
        if (fields.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new RateLimitRule(
                    clientId,
                    AlgorithmType.valueOf(fields.get("algorithm")),
                    Integer.parseInt(fields.get("limit")),
                    Integer.parseInt(fields.get("windowSeconds")),
                    Double.parseDouble(fields.getOrDefault("refillPerSecond", "0"))));
        } catch (IllegalArgumentException | NullPointerException badData) {
            // NumberFormatException is an IllegalArgumentException, so this covers bad numbers,
            // unknown algorithm names, and rules that fail RateLimitRule's own checks.
            // One broken rule must not take the client down, so fall back to the default.
            log.warn("Ignoring invalid rule stored for {}: {}", clientId, badData.getMessage());
            return Optional.empty();
        }
    }

    /** The default rule from application.yml, applied to this client. */
    public RateLimitRule defaultRule(String clientId) {
        RateLimitProperties.DefaultRule d = properties.defaultRule();
        return new RateLimitRule(clientId, d.algorithm(), d.limit(), d.windowSeconds(), d.refillPerSecond());
    }

    /** Stores (or replaces) the rule of one client. All four fields are always written, so no old field survives. */
    public void save(RateLimitRule rule) {
        connection.sync().hset(RULE_KEY_PREFIX + rule.clientId(), Map.of(
                "algorithm", rule.algorithm().name(),
                "limit", String.valueOf(rule.limit()),
                "windowSeconds", String.valueOf(rule.windowSeconds()),
                "refillPerSecond", String.valueOf(rule.refillPerSecond())));
    }

    /** Removes the rule of one client. Returns false if there was none. */
    public boolean delete(String clientId) {
        return connection.sync().del(RULE_KEY_PREFIX + clientId) > 0;
    }
}