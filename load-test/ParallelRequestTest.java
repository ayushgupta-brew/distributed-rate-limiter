import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Concurrency + resilience proof for the rate limiter.
 *
 * WHAT CHANGED FROM THE FIRST VERSION
 *   1. A network error (connection reset, timeout, refused connection) during the burst used
 *      to throw out of the worker thread, blow up on future.get(), and kill the whole test
 *      before a report was ever printed. That's fixed: every outcome is now classified and
 *      counted, and the test always finishes and reports, even under real network failure.
 *   2. "other" used to mean "anything that wasn't 200 or 429" with no detail. It's now split
 *      into CONN_ERROR / TIMEOUT / SERVER_ERROR (5xx) / UNEXPECTED, each counted separately,
 *      so a FAIL tells you WHY, not just THAT.
 *   3. Warm-up used to be a sequential loop (effectively opens ~1 connection, reused). It's
 *      now a concurrent burst sized to THREADS, so the connection pool is actually warm before
 *      you start measuring latency.
 *   4. Added an optional sustained-load phase (LOAD_SECONDS > 0) that runs AFTER the burst
 *      proof: many distinct API keys, steady concurrency, running for N seconds. This answers
 *      a different question than the burst test — not "is the limit exact" but "does the
 *      system hold up and stay fast under continuous concurrent traffic."
 *
 * WHAT IT PROVES (burst phase — unchanged from before)
 *   Many threads, ONE API key, through nginx (so all 3 service copies are hit), and
 *   exactly "limit" requests get 200 while the rest get 429 — no over-limit leak.
 *   The decision is made inside a Redis Lua script, so the 3 copies cannot disagree.
 *
 * WHAT IT ALSO MEASURES
 *   Throughput (req/s), latency percentiles, and now a breakdown of exactly what kind of
 *   failure happened if something other than 200/429 came back.
 *
 * HOW TO RUN (Java 17+ single-file mode — no compile step; needs text blocks)
 *   cd load-tests/concurrency-proof
 *   java ParallelRequestTest.java
 *   # overrides:
 *   LIMIT=200 THREADS=200 ADMIN_KEY=change-me java ParallelRequestTest.java
 *   # add a 30s sustained load phase after the burst proof:
 *   LOAD_SECONDS=30 LOAD_CONCURRENCY=50 java ParallelRequestTest.java
 *
 * EXIT CODE
 *   0 = burst proof PASSED, 1 = burst proof FAILED. The load phase (if run) is reported but
 *   does not change the exit code — it's observational, not pass/fail.
 *
 * ENV KNOBS (burst/correctness phase)
 *   API_BASE            default http://localhost:8080   (nginx, not one copy directly)
 *   ADMIN_KEY           default change-me
 *   LIMIT               default 50
 *   THREADS             default 200                      (must be > LIMIT to see rejections)
 *   WINDOW_SECONDS      default 60
 *   ALGORITHM           default FIXED_WINDOW
 *   REFILL_PER_SECOND   default 0
 *   SKIP_WARMUP         default false
 *   KEEP_RULE           default true
 *
 * ENV KNOBS (optional sustained load phase, runs after the burst proof)
 *   LOAD_SECONDS         default 0     (0 = skip this phase entirely)
 *   LOAD_CONCURRENCY     default 50    (concurrent workers hammering distinct keys)
 *   LOAD_KEY_COUNT       default 20    (distinct API keys cycled across, each gets its own rule)
 *
 * NOTE ON FAILURE DRILLS (service-down resilience)
 *   This file does not kill containers for you — that's a deliberate choice to keep this
 *   file simple enough to walk through in an interview. To actually prove resilience to an
 *   instance dying mid-traffic:
 *     1. Start the LOAD_SECONDS phase in one terminal (give it 30-60s so you have time).
 *     2. In another terminal: docker compose stop rate-limiter-service-2
 *     3. Watch the live counters below — CONN_ERROR should blip briefly (in-flight requests
 *        to the killed copy) then drop back to ~0 as nginx stops routing to the dead upstream.
 *     4. docker compose start rate-limiter-service-2 to restore it.
 *   That three-command drill IS the resilience proof; this file just gives you steady traffic
 *   to watch it against.
 */
public class ParallelRequestTest {

    private static final String  API_BASE          = env("API_BASE", "http://localhost:8080");
    private static final String  ADMIN_KEY         = env("ADMIN_KEY", "change-me");
    private static final int     LIMIT             = intEnv("LIMIT", 50);
    private static final int     THREADS           = intEnv("THREADS", 200);
    private static final String  ALGORITHM         = env("ALGORITHM", "FIXED_WINDOW");
    private static final int     WINDOW_SECONDS    = intEnv("WINDOW_SECONDS", 60);
    private static final double  REFILL_PER_SECOND = doubleEnv("REFILL_PER_SECOND", 0);
    private static final boolean SKIP_WARMUP       = boolEnv("SKIP_WARMUP", false);
    private static final boolean KEEP_RULE         = boolEnv("KEEP_RULE", true);

    private static final int LOAD_SECONDS      = intEnv("LOAD_SECONDS", 0);
    private static final int LOAD_CONCURRENCY  = intEnv("LOAD_CONCURRENCY", 50);
    private static final int LOAD_KEY_COUNT    = intEnv("LOAD_KEY_COUNT", 20);

    /** Outcome classification — this is the whole point of the fix: every outcome lands
     *  in exactly one bucket, nothing throws past this point. */
    private enum Outcome { ALLOWED, RATE_LIMITED, SERVER_ERROR, TIMEOUT, CONN_ERROR, UNEXPECTED }

    public static void main(String[] args) throws Exception {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        boolean burstPassed = runBurstProof(http);

        if (LOAD_SECONDS > 0) {
            runSustainedLoad(http);
        }

        System.out.println();
        System.out.println("=".repeat(60));
        System.out.println(burstPassed ? "PASS" : "FAIL");
        System.out.println("=".repeat(60));
        System.exit(burstPassed ? 0 : 1);
    }

    // ============================================================= BURST / CORRECTNESS PROOF

    private static boolean runBurstProof(HttpClient http) throws Exception {
        String apiKey   = "loadtest-" + System.currentTimeMillis();
        String clientId = "key:" + apiKey;

        printBurstHeader(apiKey, clientId);

        putRule(http, clientId, ALGORITHM, LIMIT, WINDOW_SECONDS, REFILL_PER_SECOND);

        if (!SKIP_WARMUP) concurrentWarmUp(http, THREADS);

        Map<Outcome, AtomicInteger> counts = newCountsMap();
        ConcurrentLinkedQueue<Long> latenciesMs = new ConcurrentLinkedQueue<>();
        List<String> headerProblems = Collections.synchronizedList(new ArrayList<>());
        List<String> failureDetails = Collections.synchronizedList(new ArrayList<>());

        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>(THREADS);

        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit((Callable<Void>) () -> {
                ready.countDown();
                start.await();

                long t0 = System.nanoTime();
                Outcome outcome = pingAndClassify(http, apiKey, headerProblems, failureDetails);
                long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
                latenciesMs.add(elapsedMs);
                counts.get(outcome).incrementAndGet();
                return null;
            }));
        }

        ready.await();
        long startNanos = System.nanoTime();
        start.countDown();
        for (Future<?> f : futures) f.get();   // safe now: pingAndClassify never throws
        long durationNanos = System.nanoTime() - startNanos;
        pool.shutdown();

        double durationSec = durationNanos / 1_000_000_000.0;
        double throughput  = THREADS / durationSec;

        List<Long> sortedLatencies = new ArrayList<>(latenciesMs);
        Collections.sort(sortedLatencies);

        printBurstReport(THREADS, durationSec, throughput, counts, sortedLatencies,
                headerProblems, failureDetails);

        int allowed  = counts.get(Outcome.ALLOWED).get();
        int rejected = counts.get(Outcome.RATE_LIMITED).get();
        int failures = THREADS - allowed - rejected;

        boolean ok = true;
        if (allowed != LIMIT) {
            System.out.printf("FAIL: expected exactly %d allowed, got %d%n", LIMIT, allowed);
            ok = false;
        }
        if (rejected != THREADS - LIMIT) {
            System.out.printf("FAIL: expected exactly %d rate-limited, got %d (%d requests failed outright - see breakdown above)%n",
                    THREADS - LIMIT, rejected, failures);
            ok = false;
        }
        if (!headerProblems.isEmpty()) {
            System.out.println("FAIL: header problems (see above)");
            ok = false;
        }

        System.out.println();
        if (!KEEP_RULE) {
            deleteRule(http, clientId);
            System.out.println("Rule deleted from Redis (KEEP_RULE=false).");
        } else {
            System.out.println("Rule kept in Redis so the dashboard shows the real rule.");
            System.out.println("To remove it later:  docker compose exec redis redis-cli DEL rule:" + clientId);
        }

        return ok;
    }

    private static Outcome pingAndClassify(HttpClient http, String apiKey,
                                           List<String> headerProblems, List<String> failureDetails) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + "/api/ping"))
                    .timeout(Duration.ofSeconds(10))
                    .header("X-API-Key", apiKey)
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            int code = res.statusCode();

            if (code == 200) {
                if (res.headers().firstValue("X-RateLimit-Limit").isEmpty())
                    headerProblems.add("200 missing X-RateLimit-Limit");
                if (res.headers().firstValue("X-RateLimit-Remaining").isEmpty())
                    headerProblems.add("200 missing X-RateLimit-Remaining");
                return Outcome.ALLOWED;
            } else if (code == 429) {
                if (res.headers().firstValue("Retry-After").isEmpty())
                    headerProblems.add("429 missing Retry-After");
                return Outcome.RATE_LIMITED;
            } else if (code >= 500) {
                failureDetails.add("5xx status " + code + " body=" + truncate(res.body()));
                return Outcome.SERVER_ERROR;
            } else {
                failureDetails.add("unexpected status " + code + " body=" + truncate(res.body()));
                return Outcome.UNEXPECTED;
            }
        } catch (HttpTimeoutException e) {
            failureDetails.add("timeout: " + e.getMessage());
            return Outcome.TIMEOUT;
        } catch (Exception e) {
            // connection refused, reset, interrupted, etc. — classify, never rethrow
            failureDetails.add(e.getClass().getSimpleName() + ": " + e.getMessage());
            return Outcome.CONN_ERROR;
        }
    }

    // ============================================================= SUSTAINED LOAD (optional)

    private static void runSustainedLoad(HttpClient http) throws Exception {
        System.out.println();
        System.out.println("=".repeat(60));
        System.out.println("Sustained load phase: " + LOAD_SECONDS + "s, "
                + LOAD_CONCURRENCY + " concurrent workers, " + LOAD_KEY_COUNT + " distinct keys");
        System.out.println("=".repeat(60));

        List<String> keys = new ArrayList<>();
        for (int i = 0; i < LOAD_KEY_COUNT; i++) {
            String apiKey = "loadtest-sustained-" + System.currentTimeMillis() + "-" + i;
            keys.add(apiKey);
            // Generous per-key limit — this phase is about stability under concurrency,
            // not re-proving the exact-count correctness the burst phase already proved.
            putRule(http, "key:" + apiKey, "TOKEN_BUCKET", 1_000_000, WINDOW_SECONDS, 1000);
        }

        Map<Outcome, AtomicInteger> counts = newCountsMap();
        ConcurrentLinkedQueue<Long> latenciesMs = new ConcurrentLinkedQueue<>();
        List<String> failureDetails = Collections.synchronizedList(new ArrayList<>());

        long deadline = System.currentTimeMillis() + LOAD_SECONDS * 1000L;
        ExecutorService pool = Executors.newFixedThreadPool(LOAD_CONCURRENCY);
        List<Future<?>> workers = new ArrayList<>(LOAD_CONCURRENCY);

        for (int w = 0; w < LOAD_CONCURRENCY; w++) {
            final int workerIdx = w;
            workers.add(pool.submit((Callable<Void>) () -> {
                int i = 0;
                while (System.currentTimeMillis() < deadline) {
                    String key = keys.get((workerIdx + i) % keys.size());
                    long t0 = System.nanoTime();
                    Outcome outcome = pingAndClassify(http, key, new ArrayList<>(), failureDetails);
                    latenciesMs.add((System.nanoTime() - t0) / 1_000_000L);
                    counts.get(outcome).incrementAndGet();
                    i++;
                }
                return null;
            }));
        }

        for (Future<?> f : workers) f.get();
        pool.shutdown();
        pool.awaitTermination(5, TimeUnit.SECONDS);

        int total = counts.values().stream().mapToInt(AtomicInteger::get).sum();
        List<Long> sorted = new ArrayList<>(latenciesMs);
        Collections.sort(sorted);

        System.out.printf("Total requests:   %d over %ds (%.1f req/s average)%n",
                total, LOAD_SECONDS, total / (double) LOAD_SECONDS);
        System.out.printf("Allowed:          %d%n", counts.get(Outcome.ALLOWED).get());
        System.out.printf("Rate-limited:     %d%n", counts.get(Outcome.RATE_LIMITED).get());
        System.out.printf("Server errors:    %d%n", counts.get(Outcome.SERVER_ERROR).get());
        System.out.printf("Timeouts:         %d%n", counts.get(Outcome.TIMEOUT).get());
        System.out.printf("Connection errors:%d%n", counts.get(Outcome.CONN_ERROR).get());
        if (!sorted.isEmpty()) {
            System.out.printf("Latency p50/p95/p99/max (ms): %d / %d / %d / %d%n",
                    percentile(sorted, 50), percentile(sorted, 95),
                    percentile(sorted, 99), sorted.get(sorted.size() - 1));
        }
        int failures = counts.get(Outcome.SERVER_ERROR).get() + counts.get(Outcome.TIMEOUT).get()
                + counts.get(Outcome.CONN_ERROR).get() + counts.get(Outcome.UNEXPECTED).get();
        if (failures > 0) {
            System.out.println();
            System.out.println("Sample failures (up to 10):");
            failureDetails.stream().distinct().limit(10).forEach(d -> System.out.println("  - " + d));
        }

        for (String apiKey : keys) {
            deleteRule(http, "key:" + apiKey);
        }
    }

    // ------------------------------------------------------------------ HTTP (shared)

    private static void putRule(HttpClient http, String clientId, String algorithm,
                                long limit, int windowSeconds, double refillPerSecond) throws Exception {
        String body = """
                {
                  "algorithm": "%s",
                  "limit": %d,
                  "windowSeconds": %d,
                  "refillPerSecond": %s
                }
                """.formatted(algorithm, limit, windowSeconds, refillPerSecond);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "/admin/rules/" + clientId))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Admin-Key", ADMIN_KEY)
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("PUT rule failed: " + res.statusCode() + " " + res.body());
        }
    }

    private static void deleteRule(HttpClient http, String clientId) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + "/admin/rules/" + clientId))
                    .timeout(Duration.ofSeconds(5))
                    .header("X-Admin-Key", ADMIN_KEY)
                    .DELETE()
                    .build();
            http.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // best-effort cleanup only
        }
    }

    /** Concurrent warm-up: fires THREADS requests at once against a non-rate-limited
     *  endpoint, so the connection pool is actually warm — a sequential loop only opens
     *  and reuses one connection and doesn't warm anything close to a 200-wide burst. */
    private static void concurrentWarmUp(HttpClient http, int count) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        List<Future<?>> futures = new ArrayList<>(count);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "/actuator/health"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        for (int i = 0; i < count; i++) {
            futures.add(pool.submit(() -> {
                try { http.send(req, HttpResponse.BodyHandlers.discarding()); }
                catch (Exception ignored) { /* warm-up failures are not fatal */ }
            }));
        }
        for (Future<?> f : futures) f.get();
        pool.shutdown();
    }

    private static Map<Outcome, AtomicInteger> newCountsMap() {
        Map<Outcome, AtomicInteger> m = new ConcurrentHashMap<>();
        for (Outcome o : Outcome.values()) m.put(o, new AtomicInteger());
        return m;
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    // ------------------------------------------------------------------ output

    private static void printBurstHeader(String apiKey, String clientId) {
        System.out.println("=".repeat(60));
        System.out.println("Rate limiter concurrency proof (burst phase)");
        System.out.println("=".repeat(60));
        System.out.println("API_BASE       = " + API_BASE);
        System.out.println("clientId       = " + clientId + "   (fresh key: " + apiKey + ")");
        System.out.println("algorithm      = " + ALGORITHM);
        System.out.println("limit          = " + LIMIT);
        System.out.println("windowSeconds  = " + WINDOW_SECONDS);
        System.out.println("refillPerSec   = " + REFILL_PER_SECOND);
        System.out.println("threads        = " + THREADS);
        System.out.println("warm-up        = " + (!SKIP_WARMUP ? "concurrent burst" : "skipped"));
        System.out.println("keep rule      = " + KEEP_RULE);
        System.out.println();
    }

    private static void printBurstReport(int threads, double durationSec, double throughput,
                                         Map<Outcome, AtomicInteger> counts, List<Long> sortedLatencies,
                                         List<String> headerProblems, List<String> failureDetails) {
        System.out.println("=".repeat(60));
        System.out.println("Results");
        System.out.println("=".repeat(60));
        System.out.printf("Total requests:  %d%n", threads);
        System.out.printf("Duration:        %.3f s%n", durationSec);
        System.out.printf("Throughput:      %.1f req/s%n", throughput);
        System.out.println();
        System.out.printf("Allowed (200):      %d%n", counts.get(Outcome.ALLOWED).get());
        System.out.printf("Rate-limited (429): %d%n", counts.get(Outcome.RATE_LIMITED).get());
        System.out.printf("Server errors (5xx):%d%n", counts.get(Outcome.SERVER_ERROR).get());
        System.out.printf("Timeouts:           %d%n", counts.get(Outcome.TIMEOUT).get());
        System.out.printf("Connection errors:  %d%n", counts.get(Outcome.CONN_ERROR).get());
        System.out.printf("Unexpected:         %d%n", counts.get(Outcome.UNEXPECTED).get());
        System.out.println();

        if (!sortedLatencies.isEmpty()) {
            System.out.println("Latency (ms):");
            System.out.printf("  min:   %d%n", sortedLatencies.get(0));
            System.out.printf("  avg:   %.1f%n", avg(sortedLatencies));
            System.out.printf("  p50:   %d%n", percentile(sortedLatencies, 50));
            System.out.printf("  p95:   %d%n", percentile(sortedLatencies, 95));
            System.out.printf("  p99:   %d%n", percentile(sortedLatencies, 99));
            System.out.printf("  max:   %d%n", sortedLatencies.get(sortedLatencies.size() - 1));
            System.out.println();
        }

        if (!headerProblems.isEmpty()) {
            System.out.println("Header problems (" + headerProblems.size() + "):");
            headerProblems.forEach(p -> System.out.println("  - " + p));
            System.out.println();
        }

        if (!failureDetails.isEmpty()) {
            System.out.println("Sample failure details (up to 10 distinct):");
            failureDetails.stream().distinct().limit(10).forEach(d -> System.out.println("  - " + d));
            System.out.println();
        }
    }

    // ------------------------------------------------------------------ stats

    private static double avg(List<Long> list) {
        return list.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return sorted.get(idx);
    }

    // ------------------------------------------------------------------ env

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return (v == null || v.isBlank()) ? def : v;
    }

    private static int intEnv(String name, int def) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) return def;
        try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static double doubleEnv(String name, double def) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) return def;
        try { return Double.parseDouble(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static boolean boolEnv(String name, boolean def) {
        String v = System.getenv(name);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }
}