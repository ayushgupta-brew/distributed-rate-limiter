package com.ayush.ratelimiterservice.Config;


import com.ayush.ratelimitercore.Algorithm.FixedWindowLimiter;
import com.ayush.ratelimitercore.Algorithm.RateLimitAlgorithm;
import com.ayush.ratelimitercore.Algorithm.SlidingWindowLimiter;
import com.ayush.ratelimitercore.Algorithm.TokenBucketLimiter;
import com.ayush.ratelimitercore.Config.AlgorithmType;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The ONLY place in the service where Redis connections and limiters are created.
 * Reads redis.host and redis.port from application.yml.
 */
@Configuration
public class RedisConfig {

    /**
     * The Lettuce client. It owns the network resources (threads, sockets).
     * destroyMethod "shutdown" releases them when the app stops.
     */
    @Bean(destroyMethod = "shutdown")
    RedisClient redisClient(@Value("${redis.host}") String host,
                            @Value("${redis.port}") int port) {
        return RedisClient.create(RedisURI.builder()
                .withHost(host)
                .withPort(port)
                // Command timeout. If Redis is slow or down, a request fails after 200 ms
                // instead of hanging. The interceptor then decides: fail-open or fail-closed.
                .withTimeout(Duration.ofMillis(200))
                .build());
    }

    /**
     * One connection shared by every request thread. Lettuce connections are thread-safe,
     * so no connection pool is needed for plain commands like EVALSHA.
     */
    @Bean(destroyMethod = "close")
    StatefulRedisConnection<String, String> redisConnection(RedisClient client) {
        return client.connect();
    }

    // One bean per algorithm. Each loads its Lua script into Redis when the app starts.

    @Bean
    FixedWindowLimiter fixedWindowLimiter(StatefulRedisConnection<String, String> connection) {
        return new FixedWindowLimiter(connection);
    }

    @Bean
    TokenBucketLimiter tokenBucketLimiter(StatefulRedisConnection<String, String> connection) {
        return new TokenBucketLimiter(connection);
    }

    @Bean
    SlidingWindowLimiter slidingWindowLimiter(StatefulRedisConnection<String, String> connection) {
        return new SlidingWindowLimiter(connection);
    }

    /**
     * Lookup table for the interceptor: rule.algorithm() -> the matching limiter.
     * Spring injects every RateLimitAlgorithm bean into the list, so adding a new
     * algorithm needs no change here.
     */
    @Bean
    Map<AlgorithmType, RateLimitAlgorithm> limiters(List<RateLimitAlgorithm> all) {
        Map<AlgorithmType, RateLimitAlgorithm> map = new EnumMap<>(AlgorithmType.class);
        for (RateLimitAlgorithm limiter : all) {
            map.put(limiter.type(), limiter);
        }
        return map;
    }
}