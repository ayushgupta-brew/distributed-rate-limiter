package com.ayush.ratelimitercore;


import com.ayush.ratelimitercore.Algorithm.*;
import com.ayush.ratelimitercore.Config.AlgorithmType;
import com.ayush.ratelimitercore.Config.RateLimitRule;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * THE KEY PROOF OF THE PROJECT.
 *
 * Claim: with many threads hitting the same client at the same moment, the limiter lets
 * through EXACTLY 'limit' requests. Not 101, not 99.
 *
 * How the test simulates a distributed system:
 *  - NODES separate limiter objects, each with its OWN Redis connection and its own loaded
 *    script. Each one stands in for one app server. They share nothing except Redis.
 *  - Many threads per node, all released at the same instant by a start gate.
 *  - Far more requests than the limit, so almost every request is a race.
 *
 * Control experiment: the same harness runs a NAIVE limiter (read the counter, then write it
 * in a separate command). It must overshoot. That shows the test can actually catch the bug,
 * and it is the reason the Lua scripts exist.
 *
 * Output: a results table is printed and saved to target/concurrency-report.md.
 * Limits of this test: all "nodes" run in one JVM on one machine, so it proves correctness
 * of the Redis side under concurrency, not network behaviour between real machines.
 */
class ConcurrencyTest extends RedisTestBase {

    private static final int NODES = 3;
    private static final int THREADS_PER_NODE = 20;
    private static final int REQUESTS_PER_THREAD = 50;
    private static final int THREADS = NODES * THREADS_PER_NODE;               // 60
    private static final int TOTAL_REQUESTS = THREADS * REQUESTS_PER_THREAD;   // 3000
    private static final int LIMIT = 100;                                      // 3000 requests chase 100 slots

    // One row per run; written to a file after all tests finish.
    private static final List<String> reportRows = new CopyOnWriteArrayList<>();

    // ------------------------------------------------------------------ the proofs

    @Test
    @DisplayName("fixed window: exactly LIMIT requests pass under concurrent load")
    void fixedWindowIsExactUnderConcurrency() throws Exception {
        String client = uniqueClientId("cc-fw");
        RateLimitRule rule = RateLimitRule.fixedWindow(client, LIMIT, 60);   // 60s window: the whole run fits inside it

        RunResult result = hammer(nodes(FixedWindowLimiter::new), client, rule);

        addToReport("Fixed window (Lua)", result);
        assertExact(result);
    }

    @Test
    @DisplayName("token bucket: exactly LIMIT requests pass under concurrent load")
    void tokenBucketIsExactUnderConcurrency() throws Exception {
        String client = uniqueClientId("cc-tb");
        // Capacity = LIMIT, refill almost zero, so no extra token appears during the run.
        RateLimitRule rule = RateLimitRule.tokenBucket(client, LIMIT, 0.0001);

        RunResult result = hammer(nodes(TokenBucketLimiter::new), client, rule);

        addToReport("Token bucket (Lua)", result);
        assertExact(result);
    }

    @Test
    @DisplayName("sliding window: exactly LIMIT requests pass under concurrent load")
    void slidingWindowIsExactUnderConcurrency() throws Exception {
        String client = uniqueClientId("cc-sw");
        RateLimitRule rule = RateLimitRule.slidingWindow(client, LIMIT, 60);

        RunResult result = hammer(nodes(SlidingWindowLimiter::new), client, rule);

        addToReport("Sliding window (Lua)", result);
        assertExact(result);
    }

    @Test
    @DisplayName("control experiment: a naive GET-then-INCR limiter lets MORE than LIMIT through")
    void naiveLimiterOvershoots() throws Exception {
        // A race is likely but not guaranteed on every single run, so we allow up to 5 attempts.
        // With 60 threads it normally overshoots on the first one.
        for (int attempt = 1; attempt <= 5; attempt++) {
            String client = uniqueClientId("cc-naive");
            RateLimitRule rule = RateLimitRule.fixedWindow(client, LIMIT, 60);

            RunResult result = hammer(nodes(NaiveFixedWindowLimiter::new), client, rule);

            if (result.allowed() > LIMIT) {
                addToReport("Naive GET+INCR (no Lua)", result);
                System.out.printf("Naive limiter let %d through when the limit was %d (attempt %d)%n",
                        result.allowed(), LIMIT, attempt);
                return;   // overshoot observed: the control experiment worked
            }
        }
        fail("The naive limiter never overshot in 5 attempts. The race did not trigger, "
                + "so this test cannot prove anything. Increase THREADS_PER_NODE.");
    }

    // ------------------------------------------------------------------ the harness

    /** What one run produced. */
    private record RunResult(int allowed, int rejected, long elapsedNanos, long[] latenciesNanos) { }

    /**
     * Starts THREADS threads (spread across the nodes), holds them at a gate, releases them
     * together, and counts the answers. Every call is timed.
     */
    private RunResult hammer(List<RateLimitAlgorithm> nodes, String client, RateLimitRule rule)
            throws Exception {

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch allThreadsReady = new CountDownLatch(THREADS);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        long[][] latencies = new long[THREADS][REQUESTS_PER_THREAD];   // each thread writes only its own row
        List<Future<Void>> futures = new ArrayList<>();

        for (int t = 0; t < THREADS; t++) {
            final int threadIndex = t;
            final RateLimitAlgorithm node = nodes.get(t % nodes.size());   // spread threads across the "servers"

            Callable<Void> worker = () -> {
                allThreadsReady.countDown();
                startGate.await();                       // wait until every thread is ready
                for (int i = 0; i < REQUESTS_PER_THREAD; i++) {
                    long start = System.nanoTime();
                    RateLimitResult result = node.tryAcquire(client, rule);
                    latencies[threadIndex][i] = System.nanoTime() - start;
                    if (result.allowed()) {
                        allowed.incrementAndGet();
                    } else {
                        rejected.incrementAndGet();
                    }
                }
                return null;
            };
            futures.add(pool.submit(worker));
        }

        allThreadsReady.await();                         // every thread is now waiting at the gate
        long begin = System.nanoTime();
        startGate.countDown();                           // open the gate: all threads start together
        for (Future<Void> future : futures) {
            future.get(60, TimeUnit.SECONDS);            // also re-throws any exception from a worker
        }
        long elapsed = System.nanoTime() - begin;
        pool.shutdown();

        long[] allLatencies = Arrays.stream(latencies).flatMapToLong(Arrays::stream).toArray();
        return new RunResult(allowed.get(), rejected.get(), elapsed, allLatencies);
    }

    /** Creates NODES limiter objects, each with its own Redis connection (= its own "server"). */
    private List<RateLimitAlgorithm> nodes(
            Function<StatefulRedisConnection<String, String>, RateLimitAlgorithm> factory) {
        List<RateLimitAlgorithm> nodes = new ArrayList<>();
        for (int i = 0; i < NODES; i++) {
            nodes.add(factory.apply(newConnection()));
        }
        return nodes;
    }

    private static void assertExact(RunResult result) {
        assertEquals(TOTAL_REQUESTS, result.allowed() + result.rejected(),
                "every request must get an answer");
        assertEquals(LIMIT, result.allowed(),
                "allowed must be exactly the limit; more means the limiter leaked under concurrency");
        assertEquals(TOTAL_REQUESTS - LIMIT, result.rejected());
    }

    // ------------------------------------------------------------------ the report

    private static void addToReport(String name, RunResult result) {
        double seconds = result.elapsedNanos() / 1_000_000_000.0;
        double throughput = TOTAL_REQUESTS / seconds;

        long[] sorted = result.latenciesNanos().clone();
        Arrays.sort(sorted);

        String row = String.format(Locale.ROOT,
                "| %s | %d (%d nodes x %d) | %d | %d | %d | %d | %,.0f | %.2f | %.2f |",
                name, THREADS, NODES, THREADS_PER_NODE, TOTAL_REQUESTS, LIMIT,
                result.allowed(), result.rejected(), throughput,
                percentileMs(sorted, 50), percentileMs(sorted, 99));
        reportRows.add(row);
        System.out.println(row);
    }

    /** Percentile of an already SORTED array of nanosecond values, returned in milliseconds. */
    private static double percentileMs(long[] sortedNanos, double percentile) {
        int index = (int) Math.ceil(percentile / 100.0 * sortedNanos.length) - 1;
        return sortedNanos[Math.max(0, index)] / 1_000_000.0;
    }

    @AfterAll
    static void writeReport() throws IOException {
        String header = "| Algorithm | Threads | Requests | Limit | Allowed | Rejected "
                + "| Throughput (req/s) | p50 (ms) | p99 (ms) |\n"
                + "|---|---|---|---|---|---|---|---|---|\n";
        Path out = Path.of("target", "concurrency-report.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, header + String.join("\n", reportRows) + "\n");
        System.out.println("Concurrency report written to " + out.toAbsolutePath());
    }

    // ------------------------------------------------------------------ the control experiment

    /**
     * A deliberately BROKEN limiter. It reads the counter and writes it in two separate
     * Redis commands, so another thread or server can slip in between them.
     *
     * Example: counter is 99. Thread A reads 99 and sees "room for one more".
     * Before A writes, thread B also reads 99. Both are allowed, so the real count is 101.
     *
     * This is exactly the bug the Lua scripts remove. Never use this class outside this test.
     */
    private static final class NaiveFixedWindowLimiter implements RateLimitAlgorithm {

        private final RedisCommands<String, String> redis;

        NaiveFixedWindowLimiter(StatefulRedisConnection<String, String> connection) {
            this.redis = connection.sync();
        }

        @Override
        public RateLimitResult tryAcquire(String clientKey, RateLimitRule rule) {
            String key = "rl:naive:" + clientKey;

            String value = redis.get(key);                         // step 1: read
            long count = value == null ? 0 : Long.parseLong(value);
            if (count >= rule.limit()) {
                return new RateLimitResult(false, 0, rule.windowSeconds());
            }

            // >>> THE RACE WINDOW: other threads and servers can read the same 'count' right here <<<

            long newCount = redis.incr(key);                       // step 2: write
            if (newCount == 1) {
                redis.expire(key, rule.windowSeconds());
            }
            return new RateLimitResult(true, Math.max(0, rule.limit() - newCount), 0);
        }

        @Override
        public AlgorithmType type() {
            return AlgorithmType.FIXED_WINDOW;
        }
    }
}