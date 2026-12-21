package com.ayush.ratelimiterservice.Controller;


import com.ayush.ratelimiterservice.Metrics.MetricKeys;
import com.ayush.ratelimiterservice.Rules.RuleStore;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only endpoints for the dashboard. They only READ what MetricsRecorder (and later the
 * ai-analyzer) wrote to Redis, so it does not matter which of the 3 service copies answers.
 *
 * Security note: these endpoints have NO login. That is fine on your laptop. In a real deployment
 * they would sit behind authentication. API keys are masked in every answer (see displayId).
 */
@RestController
public class MetricsController {

    // Upper limits, so one request cannot make this endpoint read thousands of Redis keys.
    private static final int MAX_MINUTES = 60;
    private static final int MAX_CLIENTS = 50;
    private static final int MAX_SUGGESTIONS = 50;

    private final StatefulRedisConnection<String, String> connection;
    private final RuleStore ruleStore;

    public MetricsController(StatefulRedisConnection<String, String> connection, RuleStore ruleStore) {
        this.connection = connection;
        this.ruleStore = ruleStore;
    }

    /**
     * Totals plus one point per minute (for the chart). Minutes without traffic are included as
     * zeros, so the chart has no gaps.
     */
    @GetMapping("/metrics/summary")
    public Summary summary(@RequestParam(defaultValue = "60") int minutes) {
        int window = clampMinutes(minutes);
        RedisCommands<String, String> redis = connection.sync();
        long currentMinute = MetricKeys.currentMinute();

        List<MinutePoint> points = new ArrayList<>();
        Set<String> activeClients = new HashSet<>();
        Counts total = new Counts(0, 0);

        // Oldest minute first, so the chart reads left to right.
        for (long minute = currentMinute - window + 1; minute <= currentMinute; minute++) {
            Counts minuteTotal = new Counts(0, 0);
            for (String clientId : redis.smembers(MetricKeys.clients(minute))) {
                activeClients.add(clientId);
                minuteTotal = minuteTotal.plus(readCounts(redis, minute, clientId));
            }
            points.add(new MinutePoint(minute * MetricKeys.MINUTE_MS, minuteTotal.allowed(), minuteTotal.rejected()));
            total = total.plus(minuteTotal);
        }
        return new Summary(window, total.allowed(), total.rejected(), total.rejectionPercent(),
                activeClients.size(), points);
    }

    /** The busiest clients in the last N minutes, with the rule that applies to each. */
    @GetMapping("/metrics/clients")
    public List<ClientStats> clients(@RequestParam(defaultValue = "15") int minutes) {
        int window = clampMinutes(minutes);
        RedisCommands<String, String> redis = connection.sync();
        long currentMinute = MetricKeys.currentMinute();

        Map<String, Counts> perClient = new HashMap<>();
        for (long minute = currentMinute - window + 1; minute <= currentMinute; minute++) {
            for (String clientId : redis.smembers(MetricKeys.clients(minute))) {
                perClient.merge(clientId, readCounts(redis, minute, clientId), Counts::plus);
            }
        }

        return perClient.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Counts> e) -> e.getValue().total()).reversed())
                .limit(MAX_CLIENTS)
                .map(e -> toClientStats(e.getKey(), e.getValue()))
                .toList();
    }

//    /**
//     * The newest AI suggestions. The ai-analyzer (built later) writes them, and this endpoint only reads.
//     * The agreement between the two apps, so they never call each other:
//     *   suggestions:index    sorted set, member = suggestion id, score = creation time
//     *   suggestion:{id}      hash with fields such as clientId, text, createdAt, status
//     */
//    @GetMapping("/suggestions")
//    public List<Map<String, String>> suggestions() {
//        RedisCommands<String, String> redis = connection.sync();
//        List<Map<String, String>> result = new ArrayList<>();
//
//        for (String id : redis.zrevrange("suggestions:index", 0, MAX_SUGGESTIONS - 1)) {
//            Map<String, String> fields = redis.hgetall("suggestion:" + id);
//            if (fields.isEmpty()) {
//                continue;   // the suggestion was deleted but its index entry is still there
//            }
//            Map<String, String> copy = new LinkedHashMap<>(fields);
//            copy.put("id", id);
//            copy.computeIfPresent("clientId", (field, value) -> displayId(value));
//            result.add(copy);
//        }
//        return result;
//    }

    // ------------------------------------------------------------------ helpers

    private Counts readCounts(RedisCommands<String, String> redis, long minute, String clientId) {
        Map<String, String> fields = redis.hgetall(MetricKeys.counters(minute, clientId));
        return new Counts(parse(fields.get(MetricKeys.FIELD_ALLOWED)), parse(fields.get(MetricKeys.FIELD_REJECTED)));
    }

    private ClientStats toClientStats(String clientId, Counts counts) {
        com.ayush.ratelimitercore.Config.RateLimitRule rule = ruleStore.find(clientId).orElseGet(() -> ruleStore.defaultRule(clientId));
        return new ClientStats(
                displayId(clientId),
                counts.allowed(),
                counts.rejected(),
                counts.rejectionPercent(),
                new RuleView(rule.algorithm().name(), rule.limit(), rule.windowSeconds()));
    }

    /**
     * A client id like "key:abc123xyz" contains the real API key. We never send a full key to a browser,
     * so only the first few characters are shown. IP addresses are shown as they are.
     */
    static String displayId(String clientId) {
        if (clientId.startsWith("key:")) {
            String key = clientId.substring(4);
            int visible = Math.min(4, key.length() / 2);
            return "key:" + key.substring(0, visible) + "***";
        }
        return clientId;
    }

    private static int clampMinutes(int minutes) {
        return Math.max(1, Math.min(minutes, MAX_MINUTES));
    }

    private static long parse(String number) {
        return number == null ? 0 : Long.parseLong(number);
    }

    /** Allowed and rejected counts, with the two calculations we need on them. */
    private record Counts(long allowed, long rejected) {
        Counts plus(Counts other) {
            return new Counts(allowed + other.allowed, rejected + other.rejected);
        }

        long total() {
            return allowed + rejected;
        }

        /** Rounded to one decimal place, for example 97.3. */
        double rejectionPercent() {
            return total() == 0 ? 0 : Math.round(rejected * 1000.0 / total()) / 10.0;
        }
    }

    // ----- JSON shapes (public so Jackson can read them)

    public record MinutePoint(long minuteStartEpochMs, long allowed, long rejected) {
    }

    public record Summary(int minutes, long allowed, long rejected, double rejectionPercent,
                          int activeClients, List<MinutePoint> perMinute) {
    }

    public record RuleView(String algorithm, int limit, int windowSeconds) {
    }

    public record ClientStats(String client, long allowed, long rejected, double rejectionPercent, RuleView rule) {
    }
}