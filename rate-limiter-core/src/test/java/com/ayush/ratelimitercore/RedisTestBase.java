package com.ayush.ratelimitercore;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared setup for every test that needs a real Redis.
 *
 * Why a real Redis and not a mock: the whole point of this project is that the Lua scripts
 * run atomically INSIDE Redis. A mock would test nothing that matters.
 *
 * Start Redis before running the tests:
 *     docker run -d --name redis-test -p 6379:6379 redis:7
 *
 * To use another Redis: -Dredis.uri=redis://host:6379  or the REDIS_URI environment variable.
 *
 * If Redis is not reachable the tests FAIL with a clear message. They are never silently
 * skipped, because a skipped test looks like a green build.
 */
abstract class RedisTestBase {

    private static final String DEFAULT_URI = "redis://localhost:6379";

    protected static RedisClient client;
    protected static StatefulRedisConnection<String, String> connection;

    // Extra connections used to simulate several app servers. Closed after the class finishes.
    private static final List<StatefulRedisConnection<String, String>> extraConnections =
            new CopyOnWriteArrayList<>();

    @BeforeAll
    static void connectToRedis() {
        String uri = System.getProperty("redis.uri",
                System.getenv().getOrDefault("REDIS_URI", DEFAULT_URI));
        client = RedisClient.create(RedisURI.create(uri));
        try {
            connection = client.connect();
            connection.sync().ping();   // proves Redis really answers
        } catch (RuntimeException e) {
            client.shutdown();
            throw new IllegalStateException("Cannot reach Redis at " + uri
                    + ". Start it first: docker run -d -p 6379:6379 redis:7", e);
        }
    }

    /** Opens one more connection. Each one stands in for a separate app server. */
    protected static StatefulRedisConnection<String, String> newConnection() {
        StatefulRedisConnection<String, String> extra = client.connect();
        extraConnections.add(extra);
        return extra;
    }

    @AfterAll
    static void disconnectFromRedis() {
        extraConnections.forEach(StatefulRedisConnection::close);
        extraConnections.clear();
        if (connection != null) {
            connection.close();
        }
        if (client != null) {
            client.shutdown();
        }
    }

    /**
     * A fresh client id for every test. Tests never share Redis keys, so they cannot disturb
     * each other, and we never need FLUSHALL (which would wipe someone's real data).
     */
    protected static String uniqueClientId(String label) {
        return label + "-" + UUID.randomUUID();
    }
}
