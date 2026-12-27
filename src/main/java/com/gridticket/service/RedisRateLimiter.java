package com.gridticket.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Sliding-window rate limiter backed by a Redis ZSet. Each member is a unique request id, score is
 * Redis server time in milliseconds. The check and insert run in one Lua script.
 */
@Service
public class RedisRateLimiter {

    private static final DefaultRedisScript<List> SCRIPT =
            new DefaultRedisScript<>(
                    """
                    local t = redis.call('TIME')
                    local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
                    local limit = tonumber(ARGV[1])
                    local window = tonumber(ARGV[2])
                    redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, now - window)
                    local count = redis.call('ZCARD', KEYS[1])
                    if count >= limit then
                      local oldest = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                      local retry = window
                      if oldest[2] then
                        retry = math.max(1, window - (now - tonumber(oldest[2])))
                      end
                      return {0, 0, retry}
                    end
                    redis.call('ZADD', KEYS[1], now, ARGV[3])
                    redis.call('PEXPIRE', KEYS[1], window)
                    return {1, limit - count - 1, 0}
                    """,
                    List.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Result tryAcquire(String key, int limit, long windowMs) {
        if (limit <= 0) {
            return new Result(false, 0, windowMs);
        }
        List<?> res =
                redis.execute(
                        SCRIPT,
                        List.of(key),
                        String.valueOf(limit),
                        String.valueOf(windowMs),
                        UUID.randomUUID().toString());
        if (res == null || res.size() < 3) {
            return new Result(false, 0, windowMs);
        }
        return new Result(
                ((Number) res.get(0)).longValue() == 1L,
                ((Number) res.get(1)).longValue(),
                ((Number) res.get(2)).longValue());
    }

    public record Result(boolean allowed, long remaining, long retryAfterMs) {}
}
