package com.ayush.ratelimitercore.Algorithm;

import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Loads a Lua script into Redis once, then runs it by its SHA1 hash (EVALSHA).
 *
 * Why EVALSHA and not EVAL: EVAL sends the whole script text on every request.
 * EVALSHA sends only a 40 character hash, which saves network bytes on the hot path.
 *
 * Package-private on purpose: only the limiters in this package should use it.
 */
final class LuaScriptRunner {

    private final StatefulRedisConnection<String, String> connection;
    private final String scriptBody;

    // volatile: if Redis restarts and forgets the script, one thread reloads it
    // and every other thread must see the new hash.
    private volatile String sha;

    LuaScriptRunner(StatefulRedisConnection<String, String> connection, String classpathResource) {
        this.connection = connection;
        this.scriptBody = readResource(classpathResource);
        // SCRIPT LOAD stores the script in Redis and returns its SHA1 hash.
        this.sha = connection.sync().scriptLoad(scriptBody);
    }

    /**
     * Runs the script with one Redis key and any number of arguments.
     * Redis runs the whole script as one step, so no other command can run in between.
     * That is what makes the limiter correct when many servers call it at once.
     */
    List<Object> run(String key, String... args) {
        // A Lettuce connection is thread-safe, so every request thread can share it.
        RedisCommands<String, String> redis = connection.sync();
        String[] keys = {key};
        try {
            return redis.evalsha(sha, ScriptOutputType.MULTI, keys, args);
        } catch (RedisNoScriptException scriptMissing) {
            // Redis was restarted or flushed, so the script cache is empty. Load it again and retry once.
            sha = redis.scriptLoad(scriptBody);
            return redis.evalsha(sha, ScriptOutputType.MULTI, keys, args);
        }
    }

    private static String readResource(String path) {
        try (InputStream in = LuaScriptRunner.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Lua script not found on classpath: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read Lua script: " + path, e);
        }
    }
}