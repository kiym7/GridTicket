package com.gridticket.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Screening meta cache: local Caffeine + Redis cache-aside. The seat bitmap itself is NOT cached:
 * it must stay real-time. Concurrent reloads inside one JVM are coalesced by screeningId.
 */
@Slf4j
@Service
public class ScreeningCacheService {

    private final StringRedisTemplate redis;
    private final ObjectMapper om;
    private final ScreeningMapper screeningMapper;
    private final HallMapper hallMapper;
    private final MovieMapper movieMapper;
    private final Cache<Long, ScreeningMeta> localCache;
    private final ConcurrentHashMap<Long, CompletableFuture<ScreeningMeta>> inflight =
            new ConcurrentHashMap<>();
    private final long redisTtlSeconds;
    private final long nullTtlSeconds;

    public ScreeningCacheService(
            StringRedisTemplate redis,
            ObjectMapper om,
            ScreeningMapper screeningMapper,
            HallMapper hallMapper,
            MovieMapper movieMapper,
            @Value("${gridticket.cache.local-ttl-seconds:60}") long localTtlSeconds,
            @Value("${gridticket.cache.local-max-size:5000}") long localMaxSize,
            @Value("${gridticket.cache.screening-ttl-seconds:1800}") long redisTtlSeconds,
            @Value("${gridticket.cache.null-ttl-seconds:120}") long nullTtlSeconds) {
        this.redis = redis;
        this.om = om;
        this.screeningMapper = screeningMapper;
        this.hallMapper = hallMapper;
        this.movieMapper = movieMapper;
        this.redisTtlSeconds = redisTtlSeconds;
        this.nullTtlSeconds = nullTtlSeconds;
        this.localCache =
                Caffeine.newBuilder()
                        .expireAfterWrite(Duration.ofSeconds(localTtlSeconds))
                        .maximumSize(localMaxSize)
                        .build();
    }

    public ScreeningMeta getMeta(long screeningId) {
        ScreeningMeta local = localCache.getIfPresent(screeningId);
        if (local != null) {
            return local;
        }
        ScreeningMeta cached = readRedis(screeningId);
        if (cached != null) {
            localCache.put(screeningId, cached);
            return cached;
        }
        if (isNullCached(screeningId)) {
            throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
        }
        return loadWithSingleFlight(screeningId);
    }

    private ScreeningMeta readRedis(long screeningId) {
        try {
            String json = redis.opsForValue().get(RedisKeys.screeningMeta(screeningId));
            if (json == null) {
                return null;
            }
            JsonNode node = om.readTree(json);
            if (node == null || !node.isObject()) {
                return invalidateCache(screeningId);
            }
            // Old logical-expiry cache wrote {"data": ..., "expireAt": ...}. Treat it as a miss
            // instead of trying to deserialize the wrapper as ScreeningMeta.
            if (node.has("data") || node.has("expireAt")) {
                return invalidateCache(screeningId);
            }
            ScreeningMeta meta = om.treeToValue(node, ScreeningMeta.class);
            if (meta == null
                    || meta.getScreeningId() == null
                    || meta.getScreeningId() != screeningId
                    || meta.getRows() == null
                    || meta.getCols() == null
                    || meta.getStatus() == null
                    || meta.getStartTime() == null) {
                return invalidateCache(screeningId);
            }
            return meta;
        } catch (Exception e) {
            log.warn("read screening cache failed, screeningId={}", screeningId, e);
            return invalidateCache(screeningId);
        }
    }

    private ScreeningMeta invalidateCache(long screeningId) {
        try {
            redis.delete(RedisKeys.screeningMeta(screeningId));
        } catch (Exception e) {
            log.warn("delete invalid screening cache failed, screeningId={}", screeningId, e);
        }
        return null;
    }

    private boolean isNullCached(long screeningId) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(RedisKeys.screeningNull(screeningId)));
        } catch (Exception e) {
            log.warn("read screening null cache failed, screeningId={}", screeningId, e);
            return false;
        }
    }

    private ScreeningMeta loadWithSingleFlight(long screeningId) {
        CompletableFuture<ScreeningMeta> mine = new CompletableFuture<>();
        CompletableFuture<ScreeningMeta> existing = inflight.putIfAbsent(screeningId, mine);
        if (existing != null) {
            try {
                return existing.join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new BizException(ErrorCode.INTERNAL, "场次查询失败");
            }
        }
        try {
            ScreeningMeta meta = loadAndCache(screeningId);
            mine.complete(meta);
            return meta;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inflight.remove(screeningId, mine);
        }
    }

    private ScreeningMeta loadAndCache(long screeningId) {
        ScreeningMeta meta = loadFromDb(screeningId);
        if (meta == null) {
            writeNullCache(screeningId);
            throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
        }
        localCache.put(screeningId, meta);
        writeRedis(screeningId, meta);
        return meta;
    }

    private void writeRedis(long screeningId, ScreeningMeta meta) {
        try {
            long jitter = Math.round(redisTtlSeconds * 0.1);
            long ttl =
                    Math.max(
                            60,
                            redisTtlSeconds
                                    + ThreadLocalRandom.current().nextLong(-jitter, jitter + 1));
            redis.opsForValue()
                    .set(
                            RedisKeys.screeningMeta(screeningId),
                            om.writeValueAsString(meta),
                            Duration.ofSeconds(ttl));
        } catch (Exception e) {
            log.warn("write screening cache failed, screeningId={}", screeningId, e);
        }
    }

    private void writeNullCache(long screeningId) {
        try {
            redis.opsForValue()
                    .set(
                            RedisKeys.screeningNull(screeningId),
                            "1",
                            Duration.ofSeconds(nullTtlSeconds));
        } catch (Exception e) {
            log.warn("write screening null cache failed, screeningId={}", screeningId, e);
        }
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
}
