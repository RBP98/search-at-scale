package com.example.search;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

public class RedisCache implements AutoCloseable {
    private final RedisClient client;
    private final StatefulRedisConnection<String, String> conn;
    private final RedisCommands<String, String> cmd;

    public RedisCache(String url) {
        this.client = RedisClient.create(url); // e.g., redis://redis:6379
        this.conn = client.connect();
        this.cmd = conn.sync();
    }

    public String get(String key) {
        return cmd.get(key);
    }

    public void set(String key, String val, int ttlSeconds) {
        cmd.setex(key, ttlSeconds, val);
    }

    public boolean tryLock(String key, int ttlMillis) {
        // SET NX PX ttl
        String ok = cmd.set(key, "1", io.lettuce.core.SetArgs.Builder.nx().px(ttlMillis));
        return "OK".equals(ok);
    }

    public void del(String key) {
        cmd.del(key);
    }

    public static int ttlWithJitter(int baseSeconds) {
        int jitter = ThreadLocalRandom.current().nextInt(-baseSeconds / 10, baseSeconds / 10 + 1);
        return Math.max(60, baseSeconds + jitter);
    }

    @Override
    public void close() {
        try { conn.close(); } finally {
            client.shutdown(Duration.ofSeconds(2), Duration.ofSeconds(2));
        }
    }

    public boolean healthy() {
        try { return "PONG".equalsIgnoreCase(cmd.ping()); }
        catch (Exception e) { return false; }
    }


}