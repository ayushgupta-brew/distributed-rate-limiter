package com.ayush.ratelimiterservice.Controller;


import com.ayush.ratelimitercore.Config.RateLimitRule;
import com.ayush.ratelimiterservice.Config.RateLimitProperties;
import com.ayush.ratelimiterservice.Rules.RuleStore;
import com.ayush.ratelimitercore.Config.AlgorithmType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Create, read and delete the rate limit rule of one client.
 *
 * The {clientId} is the FULL id the interceptor uses:
 *   "key:demo"      the rule for API key "demo"  (sent by the client in the X-API-Key header)
 *   "ip:10.0.0.7"   the rule for one IP address
 * Changes apply to the very next request, because RuleStore reads Redis every time (no cache).
 *
 * Every call needs the header  X-Admin-Key: <ratelimit.admin-key>.
 * Without that, any client could raise its own limit, and a limiter that can be bypassed is broken.
 */
@RestController
@RequestMapping("/admin/rules")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);
    private static final String DEFAULT_ADMIN_KEY = "change-me";
    private static final int MAX_CLIENT_ID_LENGTH = 200;

    private final RuleStore ruleStore;
    private final byte[] adminKey;

    public AdminController(RuleStore ruleStore, RateLimitProperties properties) {
        this.ruleStore = ruleStore;
        String key = properties.adminKey() == null ? "" : properties.adminKey();
        this.adminKey = key.getBytes(StandardCharsets.UTF_8);

        if (key.isEmpty()) {
            log.warn("ratelimit.admin-key is empty: every /admin request will be refused");
        } else if (DEFAULT_ADMIN_KEY.equals(key)) {
            log.warn("ratelimit.admin-key still has the default value. Set ADMIN_KEY before sharing this service.");
        }
    }

    @GetMapping("/{clientId}")
    public RateLimitRule get(@PathVariable String clientId,
                             @RequestHeader(value = "X-Admin-Key", required = false) String providedKey) {
        requireAdmin(providedKey);
        return ruleStore.find(clientId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No rule stored for " + clientId));
    }

    @PutMapping("/{clientId}")
    public RateLimitRule put(@PathVariable String clientId,
                             @RequestHeader(value = "X-Admin-Key", required = false) String providedKey,
                             @Valid @RequestBody RuleRequest body) {
        requireAdmin(providedKey);
        requireValidClientId(clientId);

        RateLimitRule rule;
        try {
            // RateLimitRule checks its own numbers as well, so bad data can never reach Redis.
            rule = new RateLimitRule(clientId, body.algorithm(), body.limit(),
                    body.windowSeconds(), body.refillPerSecond());
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage());
        }
        ruleStore.save(rule);
        return rule;
    }

    @DeleteMapping("/{clientId}")
    public ResponseEntity<Void> delete(@PathVariable String clientId,
                                       @RequestHeader(value = "X-Admin-Key", required = false) String providedKey) {
        requireAdmin(providedKey);
        // After deleting, the client falls back to the default rule from application.yml.
        return ruleStore.delete(clientId)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    /** The JSON body of PUT. The @ annotations give the caller a clear 400 error for bad input. */
    public record RuleRequest(
            @NotNull AlgorithmType algorithm,
            @Min(1) int limit,
            @Min(1) int windowSeconds,
            @PositiveOrZero double refillPerSecond) {
    }

    /**
     * Compares the keys in constant time (MessageDigest.isEqual). A normal equals() stops at the first
     * different character, and an attacker could measure that tiny time difference to guess the key.
     */
    private void requireAdmin(String providedKey) {
        byte[] provided = providedKey == null ? new byte[0] : providedKey.getBytes(StandardCharsets.UTF_8);
        // An empty configured key means "admin disabled". Never let an empty header match it.
        if (adminKey.length == 0 || !MessageDigest.isEqual(provided, adminKey)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing or wrong X-Admin-Key");
        }
    }

    /**
     * The interceptor only ever looks up ids that start with "key:" or "ip:".
     * A rule saved as just "demo" would be stored fine but would NEVER apply, and nothing would tell you.
     * Refusing it here removes that trap.
     */
    private void requireValidClientId(String clientId) {
        boolean knownPrefix = clientId.startsWith("key:") || clientId.startsWith("ip:");
        if (!knownPrefix || clientId.length() > MAX_CLIENT_ID_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "clientId must start with 'key:' or 'ip:' (for example key:demo) and be at most "
                            + MAX_CLIENT_ID_LENGTH + " characters");
        }
    }
}