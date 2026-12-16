package com.gridticket.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.Hall;
import com.gridticket.domain.Movie;
import com.gridticket.domain.Screening;
import com.gridticket.dto.ScreeningMeta;
import com.gridticket.mapper.HallMapper;
import com.gridticket.mapper.MovieMapper;
import com.gridticket.mapper.ScreeningMapper;
import com.gridticket.redis.RedisKeys;

import lombok.extern.slf4j.Slf4j;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Screening meta cache: logical expiry + null cache + rebuild lock (double check). The seat bitmap
 * itself is NOT cached: it must stay real-time.
 */
@Slf4j
@Service
public class ScreeningCacheService {

    private final StringRedisTemplate redis;
    private final ObjectMapper om;
    private final RedissonClient redisson;
    private final ScreeningMapper screeningMapper;
    private final HallMapper hallMapper;
    private final MovieMapper movieMapper;
    private final Executor cacheRebuildExecutor;

    @Value("${gridticket.cache.screening-ttl-seconds:1800}")
    private long logicalTtlSeconds;

    @Value("${gridticket.cache.null-ttl-seconds:120}")
    private long nullTtlSeconds;

    public ScreeningCacheService(
            StringRedisTemplate redis,
            ObjectMapper om,
            RedissonClient redisson,
            ScreeningMapper screeningMapper,
            HallMapper hallMapper,
            MovieMapper movieMapper,
            Executor cacheRebuildExecutor) {
        this.redis = redis;
        this.om = om;
        this.redisson = redisson;
        this.screeningMapper = screeningMapper;
        this.hallMapper = hallMapper;
        this.movieMapper = movieMapper;
        this.cacheRebuildExecutor = cacheRebuildExecutor;
    }

    public ScreeningMeta getMeta(long screeningId) {
        String key = RedisKeys.screeningMeta(screeningId);
        String json = redis.opsForValue().get(key);
        if (json != null) {
            try {
                Envelope env = om.readValue(json, Envelope.class);
                if (env.expireAt > System.currentTimeMillis()) {
                    return env.data;
                }
                asyncRebuild(screeningId, key);
                return env.data;
            } catch (Exception e) {
                log.warn("bad screening cache json, key={}", key, e);
            }
        }
        if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.screeningNull(screeningId)))) {
            throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
        }
        return loadWithLock(screeningId, key);
    }

    private ScreeningMeta loadWithLock(long screeningId, String key) {
        RLock lock = redisson.getLock(RedisKeys.cacheLock(key));
        boolean locked = false;
        try {
            locked = lock.tryLock(2, 5, TimeUnit.SECONDS);
            if (!locked) {
                String json = redis.opsForValue().get(key);
                if (json != null) {
                    Envelope env = om.readValue(json, Envelope.class);
                    return env.data;
                }
                throw new BizException(ErrorCode.SCREENING_NOT_FOUND, "场次缓存正在重建,请重试");
            }
            // double check
            String again = redis.opsForValue().get(key);
            if (again != null) {
                return om.readValue(again, Envelope.class).data;
            }
            ScreeningMeta meta = loadFromDb(screeningId);
            if (meta == null) {
                redis.opsForValue()
                        .set(
                                RedisKeys.screeningNull(screeningId),
                                "1",
                                Duration.ofSeconds(nullTtlSeconds));
                throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
            }
            writeCache(key, meta);
            return meta;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL, "场次查询失败");
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void asyncRebuild(long screeningId, String key) {
        RLock lock = redisson.getLock(RedisKeys.cacheLock(key));
        boolean locked;
        try {
            // leaseTime is used on purpose: the lock is released by expiry (a Redisson lock is
            // thread-bound
            // and cannot be unlocked from the async rebuild thread).
            locked = lock.tryLock(0, 3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (!locked) {
            return;
        }
        cacheRebuildExecutor.execute(
                () -> {
                    try {
                        ScreeningMeta meta = loadFromDb(screeningId);
                        if (meta != null) {
                            writeCache(key, meta);
                        }
                    } catch (Exception e) {
                        log.warn("async rebuild failed, screeningId={}", screeningId, e);
                    }
                });
    }

    private void writeCache(String key, ScreeningMeta meta) throws Exception {
        Envelope env = new Envelope();
        env.data = meta;
        env.expireAt = System.currentTimeMillis() + logicalTtlSeconds * 1000L;
        // physical TTL = 2x logical TTL, so an expired envelope is still readable for
        // stale-while-revalidate
        redis.opsForValue()
                .set(key, om.writeValueAsString(env), Duration.ofSeconds(logicalTtlSeconds * 2));
    }

    private ScreeningMeta loadFromDb(long screeningId) {
        Screening s = screeningMapper.selectById(screeningId);
        if (s == null) {
            return null;
        }
        Hall h = hallMapper.selectById(s.getHallId());
        Movie m = movieMapper.selectById(s.getMovieId());
        ScreeningMeta meta = new ScreeningMeta();
        meta.setScreeningId(s.getId());
        meta.setMovieId(s.getMovieId());
        meta.setMovieTitle(m == null ? "" : m.getTitle());
        meta.setHallId(s.getHallId());
        meta.setHallName(h == null ? "" : h.getName());
        meta.setCinemaId(h == null ? null : h.getCinemaId());
        meta.setRows(h == null ? 0 : h.getRowCount());
        meta.setCols(h == null ? 0 : h.getColCount());
        meta.setPrice(s.getPrice());
        meta.setStartTime(s.getStartTime());
        meta.setEndTime(s.getEndTime());
        meta.setStatus(s.getStatus());
        return meta;
    }

    public static class Envelope {
        public ScreeningMeta data;
        public long expireAt;
    }
}
