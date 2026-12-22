import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Concurrency proof for the rate limiter.
 *
 * WHAT IT PROVES
 *   Many threads, ONE API key, through nginx (so all 3 service copies are hit), and
 *   exactly "limit" requests get 200 while the rest get 429 — no over-limit leak.
 *   The decision is made inside a Redis Lua script, so the 3 copies cannot disagree.
 *
 * WHAT IT ALSO MEASURES
 *   Throughput (req/s) and latency percentiles (min/avg/p50/p95/p99/max). Those are the
 *   numbers you put in the README "concurrency test results" table.
 *
 * HOW IT WORKS (in order)
 *   1. Fresh API key per run — no leftover state from a previous run can affect this one.
 *   2. PUT a deterministic rule for that key (FIXED_WINDOW, 60s window, refill 0).
 *      A 60s fixed window cannot refill mid-test, so the allowed count is EXACTLY "limit".
 *   3. Small warm-up on /actuator/health (not rate-limited) so nginx/connection pool
 *      are warm and the latency numbers reflect steady state, not cold start.
 *   4. Fire all threads at once (CountDownLatch). Every thread waits for the same "go" signal
 *      so the burst really is parallel, not staggered.
 *   5. Assert: allowed == limit, rejected == threads - limit, other == 0, headers present.
 *   6. By default the rule is KEPT in Redis so the dashboard shows the real algorithm/limit
 *      (otherwise MetricsController falls back to the default TOKEN_BUCKET/100). Set
 *      KEEP_RULE=false to delete it at the end.
 *
 * HOW TO RUN (Java 11+ single-file mode — no compile step; needs JDK 15+ for text blocks)
 *   cd load-tests/concurrency-proof
 *   java ParallelRequestTest.java
 *   # overrides:
 *   LIMIT=200 THREADS=200 ADMIN_KEY=change-me java ParallelRequestTest.java
 *
 * EXIT CODE
 *   0 = PASS, 1 = FAIL — safe for CI.
 *
 * ENV KNOBS
 *   API_BASE            default http://localhost:8080   (backend nginx, not one copy)
 *   ADMIN_KEY           default change-me               (matches docker-compose .env)
 *   LIMIT               default 50                      (rule limit)
 *   THREADS             default 200                     (must be > LIMIT to see rejections)
 *   WINDOW_SECONDS      default 60
 *   ALGORITHM           default FIXED_WINDOW            (TOKEN_BUCKET / SLIDING_WINDOW also work with refill 0)
 *   REFILL_PER_SECOND   default 0                       (keep 0 for deterministic counts)
 *   SKIP_WARMUP         default false                   (set true to skip the warm-up burst)
 *   KEEP_RULE           default true                    (false = delete the rule at the end)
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

    // Keep the test rule in Redis when the run finishes, so the dashboard shows the real
    // algorithm/limit (otherwise MetricsController falls back to the default TOKEN_BUCKET/100).
    // Set KEEP_RULE=false to clean up.
    private static final boolean KEEP_RULE         = boolEnv("KEEP_RULE", true);

    public static void main(String[] args) throws Exception {
        // Fresh key per run — no rule, no window counter, no token bucket state left over.
        String apiKey   = "loadtest-" + System.currentTimeMillis();
        String clientId = "key:" + apiKey;

        printHeader(apiKey, clientId);

        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)   // nginx default; avoids upgrade dance
                .build();

        // 1) Store the rule BEFORE firing. Without it the interceptor ignores the API key
        //    and limits by IP with the default token bucket — that would not test what we
        //    want (a specific key at a specific limit).
        putRule(http, clientId);

        // 2) Warm-up: hit a non-rate-limited endpoint so connection pools are open and nginx
        //    isn't cold. Does NOT touch the limiter or consume tokens.
        if (!SKIP_WARMUP) warmUp(http);

        // 3) Fire all threads together.
        AtomicInteger allowed  = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger other    = new AtomicInteger();
        ConcurrentLinkedQueue<Long> latenciesMs = new ConcurrentLinkedQueue<>();
        List<String> headerProblems = Collections.synchronizedList(new ArrayList<>());

        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>(THREADS);

        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit((Callable<Void>) () -> {
                ready.countDown();   // tell main "this thread is armed"
                start.await();       // wait for the go signal

                long t0 = System.nanoTime();
                HttpResponse<String> res = sendPing(http, apiKey);
                long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
                latenciesMs.add(elapsedMs);

                int code = res.statusCode();
                if (code == 200) {
                    allowed.incrementAndGet();
                    checkAllowedHeaders(res, headerProblems);
                } else if (code == 429) {
                    rejected.incrementAndGet();
                    checkRejectedHeaders(res, headerProblems);
                } else {
                    other.incrementAndGet();
                    headerProblems.add("unexpected status " + code + " body=" + res.body());
                }
                return null;
            }));
        }

        ready.await();                       // all 200 threads armed
        long startNanos = System.nanoTime();
        start.countDown();                   // GO
        for (Future<?> f : futures) f.get(); // wait for all to finish
        long durationNanos = System.nanoTime() - startNanos;
        pool.shutdown();

        // 4) Report.
        double durationSec = durationNanos / 1_000_000_000.0;
        double throughput  = THREADS / durationSec;

        List<Long> sortedLatencies = new ArrayList<>(latenciesMs);
        Collections.sort(sortedLatencies);

        printReport(THREADS, durationSec, throughput,
                allowed.get(), rejected.get(), other.get(),
                sortedLatencies, headerProblems);

        // 5) Assertions — the actual proof.
        boolean ok = true;
        if (allowed.get() != LIMIT) {
            System.out.printf("FAIL: expected exactly %d allowed, got %d%n", LIMIT, allowed.get());
            ok = false;
        }
        if (rejected.get() != THREADS - LIMIT) {
            System.out.printf("FAIL: expected exactly %d rejected, got %d%n", THREADS - LIMIT, rejected.get());
            ok = false;
        }
        if (other.get() != 0) {
            System.out.printf("FAIL: %d requests had an unexpected status%n", other.get());
            ok = false;
        }
        if (!headerProblems.isEmpty()) {
            System.out.println("FAIL: header problems (see above)");
            ok = false;
        }

        // 6) Cleanup is optional: by default we KEEP the rule so the dashboard can display
        //    the algorithm/limit that was actually tested. Set KEEP_RULE=false to remove it.
        System.out.println();
        if (!KEEP_RULE) {
            deleteRule(http, clientId);
            System.out.println("Rule deleted from Redis (KEEP_RULE=false).");
        } else {
            System.out.println("Rule kept in Redis so the dashboard shows the real rule.");
            System.out.println("To remove it later:  docker compose exec redis redis-cli DEL rule:" + clientId);
        }

        System.out.println();
        System.out.println("=".repeat(60));
        System.out.println(ok ? "PASS" : "FAIL");
        System.out.println("=".repeat(60));
        System.exit(ok ? 0 : 1);
    }

    // ------------------------------------------------------------------ HTTP

    private static void putRule(HttpClient http, String clientId) throws Exception {
        String body = """
                {
                  "algorithm": "%s",
                  "limit": %d,
                  "windowSeconds": %d,
                  "refillPerSecond": %s
                }
                """.formatted(ALGORITHM, LIMIT, WINDOW_SECONDS, REFILL_PER_SECOND);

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

    private static void deleteRule(HttpClient http, String clientId) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "/admin/rules/" + clientId))
                .timeout(Duration.ofSeconds(5))
                .header("X-Admin-Key", ADMIN_KEY)
                .DELETE()
                .build();
        http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static void warmUp(HttpClient http) throws Exception {
        // /actuator/health is NOT rate-limited (interceptor only matches /api/**).
        // This opens connections and warms nginx without consuming tokens.
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "/actuator/health"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        for (int i = 0; i < 20; i++) {
            try { http.send(req, HttpResponse.BodyHandlers.discarding()); }
            catch (Exception ignored) { /* warm-up failures are not fatal */ }
        }
    }

    private static HttpResponse<String> sendPing(HttpClient http, String apiKey) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + "/api/ping"))
                    .timeout(Duration.ofSeconds(10))
                    .header("X-API-Key", apiKey)
                    .GET()
                    .build();
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void checkAllowedHeaders(HttpResponse<String> res, List<String> problems) {
        if (res.headers().firstValue("X-RateLimit-Limit").isEmpty())
            problems.add("200 missing X-RateLimit-Limit");
        if (res.headers().firstValue("X-RateLimit-Remaining").isEmpty())
            problems.add("200 missing X-RateLimit-Remaining");
    }

    private static void checkRejectedHeaders(HttpResponse<String> res, List<String> problems) {
        if (res.headers().firstValue("Retry-After").isEmpty())
            problems.add("429 missing Retry-After");
    }

    // ------------------------------------------------------------------ output

    private static void printHeader(String apiKey, String clientId) {
        System.out.println("=".repeat(60));
        System.out.println("Rate limiter concurrency proof");
        System.out.println("=".repeat(60));
        System.out.println("API_BASE       = " + API_BASE);
        System.out.println("clientId       = " + clientId + "   (fresh key: " + apiKey + ")");
        System.out.println("algorithm      = " + ALGORITHM);
        System.out.println("limit          = " + LIMIT);
        System.out.println("windowSeconds  = " + WINDOW_SECONDS);
        System.out.println("refillPerSec   = " + REFILL_PER_SECOND);
        System.out.println("threads        = " + THREADS);
        System.out.println("warm-up        = " + (!SKIP_WARMUP));
        System.out.println("keep rule      = " + KEEP_RULE);
        System.out.println();
    }

    private static void printReport(int threads, double durationSec, double throughput,
                                    int allowed, int rejected, int other,
                                    List<Long> sortedLatencies, List<String> headerProblems) {
        System.out.println("=".repeat(60));
        System.out.println("Results");
        System.out.println("=".repeat(60));
        System.out.printf("Total requests:  %d%n", threads);
        System.out.printf("Concurrency:     %d%n", threads);
        System.out.printf("Duration:        %.3f s%n", durationSec);
        System.out.printf("Throughput:      %.1f req/s%n", throughput);
        System.out.println();
        System.out.printf("Allowed (200):   %d%n", allowed);
        System.out.printf("Rejected (429):  %d%n", rejected);
        System.out.printf("Other errors:    %d%n", other);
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
    }

    // ------------------------------------------------------------------ stats

    private static double avg(List<Long> list) {
        return list.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    /** Nearest-rank percentile on a pre-sorted list. */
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