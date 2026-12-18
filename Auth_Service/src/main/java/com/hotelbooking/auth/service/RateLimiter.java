package com.hotelbooking.auth.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fixed-window counter in Redis (atomic INCR + PEXPIRE in one Lua script), shared by all Auth instances.
 * <p>
 * If Redis is unavailable the limiter degrades to a per-instance in-memory window instead of failing open completely:
 * limits stay enforced per instance (weaker across instances) and login keeps working. Persistent account-level
 * protections (failed-attempt counters, lock, OTP cooldown) live in MySQL and do not depend on Redis.
 */
@Slf4j
@Component
public class RateLimiter {

    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return current
            """, Long.class);

    private final StringRedisTemplate redis;
    private final Map<String, LocalWindow> fallback = new ConcurrentHashMap<>();

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** @return true if the call is allowed (counter after increment is within {@code limit}). */
    public boolean tryAcquire(String key, int limit, Duration window) {
        String redisKey = "ratelimit:" + key;
        try {
            Long count = redis.execute(INCR_SCRIPT, List.of(redisKey), String.valueOf(window.toMillis()));
            return count != null && count <= limit;
        } catch (RuntimeException ex) {
            log.warn("Redis unavailable for rate limiting ({}); using in-memory fallback", ex.getClass().getSimpleName());
            return fallback.compute(redisKey, (k, w) -> w == null || w.expired() ? new LocalWindow(window) : w).incrementAndCheck(limit);
        }
    }

    public void reset(String key) {
        String redisKey = "ratelimit:" + key;
        fallback.remove(redisKey);
        try {
            redis.delete(redisKey);
        } catch (RuntimeException ex) {
            log.debug("Could not reset rate-limit key in Redis: {}", ex.getMessage());
        }
    }

    private static final class LocalWindow {
        private final long expiresAt;
        private int count;

        LocalWindow(Duration window) {
            this.expiresAt = System.currentTimeMillis() + window.toMillis();
        }

        boolean expired() {
            return System.currentTimeMillis() > expiresAt;
        }

        synchronized boolean incrementAndCheck(int limit) {
            return ++count <= limit;
        }
    }
}
