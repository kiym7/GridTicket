package com.gridticket.service;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.redis.RedisKeys;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Holiday traffic protection for the write path. Three sliding-window QPS limits and two
 * in-flight bulkheads are checked in one Lua call; release is also one Lua call.
 */
@Service
public class TrafficGuard {

    private static final DefaultRedisScript<Long> ACQUIRE_ORDER =
            new DefaultRedisScript<>(
                    """
                    local t = redis.call('TIME')
                    local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
                    local window = tonumber(ARGV[4])
                    local function pruneAndCount(key)
                      redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
                      return redis.call('ZCARD', key)
                    end
                    if pruneAndCount(KEYS[1]) >= tonumber(ARGV[1]) then return 0 end
                    if pruneAndCount(KEYS[2]) >= tonumber(ARGV[2]) then return 0 end
                    if pruneAndCount(KEYS[3]) >= tonumber(ARGV[3]) then return 0 end
                    local globalInflight = tonumber(redis.call('GET', KEYS[4]) or '0')
                    if globalInflight >= tonumber(ARGV[5]) then return 0 end
                    local screeningInflight = tonumber(redis.call('GET', KEYS[5]) or '0')
                    if screeningInflight >= tonumber(ARGV[6]) then return 0 end
                    redis.call('ZADD', KEYS[1], now, ARGV[8])
                    redis.call('ZADD', KEYS[2], now, ARGV[8])
                    redis.call('ZADD', KEYS[3], now, ARGV[8])
                    redis.call('PEXPIRE', KEYS[1], window)
                    redis.call('PEXPIRE', KEYS[2], window)
                    redis.call('PEXPIRE', KEYS[3], window)
                    redis.call('INCR', KEYS[4])
                    redis.call('PEXPIRE', KEYS[4], ARGV[7])
                    redis.call('INCR', KEYS[5])
                    redis.call('PEXPIRE', KEYS[5], ARGV[7])
                    return 1
                    """,
                    Long.class);

    private static final DefaultRedisScript<Long> RELEASE_ORDER =
            new DefaultRedisScript<>(
                    """
                    for i = 1, 2 do
                      local current = tonumber(redis.call('GET', KEYS[i]) or '0')
                      if current <= 1 then
                        redis.call('DEL', KEYS[i])
                      else
                        redis.call('DECR', KEYS[i])
                      end
                    end
                    return 1
                    """,
                    Long.class);

    private final StringRedisTemplate redis;
    private final MetricsService metrics;
    private final int globalQps;
    private final int screeningQps;
    private final int userQps;
    private final int globalInflight;
    private final int screeningInflight;
    private final long inflightTtlMs;

    public TrafficGuard(
            StringRedisTemplate redis,
            MetricsService metrics,
            @Value("${gridticket.traffic.order-global-qps:300}") int globalQps,
            @Value("${gridticket.traffic.order-screening-qps:80}") int screeningQps,
            @Value("${gridticket.traffic.order-user-qps:10}") int userQps,
            @Value("${gridticket.traffic.order-global-inflight:40}") int globalInflight,
            @Value("${gridticket.traffic.order-screening-inflight:20}") int screeningInflight,
            @Value("${gridticket.traffic.inflight-ttl-ms:30000}") long inflightTtlMs) {
        this.redis = redis;
        this.metrics = metrics;
        this.globalQps = globalQps;
        this.screeningQps = screeningQps;
        this.userQps = userQps;
        this.globalInflight = globalInflight;
        this.screeningInflight = screeningInflight;
        this.inflightTtlMs = inflightTtlMs;
    }

    public void acquireOrder(Long userId, String channelCode, long screeningId) {
        String actorKey =
                userId != null
                        ? RedisKeys.orderRateUser(userId)
                        : RedisKeys.orderRateChannel(channelCode);
        Long result =
                redis.execute(
                        ACQUIRE_ORDER,
                        List.of(
                                RedisKeys.orderRateGlobal(),
                                RedisKeys.orderRateScreening(screeningId),
                                actorKey,
                                RedisKeys.orderInflightGlobal(),
                                RedisKeys.orderInflightScreening(screeningId)),
                        String.valueOf(globalQps),
                        String.valueOf(screeningQps),
                        String.valueOf(userQps),
                        "1000",
                        String.valueOf(globalInflight),
                        String.valueOf(screeningInflight),
                        String.valueOf(inflightTtlMs),
                        UUID.randomUUID().toString());
        if (!Long.valueOf(1L).equals(result)) {
            reject();
        }
    }

    public void releaseOrder(long screeningId) {
        redis.execute(
                RELEASE_ORDER,
                List.of(
                        RedisKeys.orderInflightScreening(screeningId),
                        RedisKeys.orderInflightGlobal()));
    }

    private void reject() {
        metrics.trafficRejected();
        throw new BizException(ErrorCode.RATE_LIMITED, "当前购票人数较多，请稍后重试");
    }
}
