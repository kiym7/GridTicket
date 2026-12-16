package com.gridticket.redis;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Seat reservations use one Lua call so "check all -> set all -> zadd" is atomic. */
@Component
public class SeatOps {

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> occupyScript;
    private final DefaultRedisScript<Long> releaseScript;
    private final DefaultRedisScript<Long> markScript;
    private final DefaultRedisScript<List> bucketScript;

    public SeatOps(StringRedisTemplate redis) {
        this.redis = redis;
        this.occupyScript = script("lua/seat_occupy.lua", Long.class);
        this.releaseScript = script("lua/seat_release.lua", Long.class);
        this.markScript = script("lua/seat_mark.lua", Long.class);
        this.bucketScript = script("lua/token_bucket.lua", List.class);
    }

    private static <T> DefaultRedisScript<T> script(String path, Class<T> type) {
        try {
            String text =
                    new String(
                            new ClassPathResource(path).getInputStream().readAllBytes(),
                            StandardCharsets.UTF_8);
            DefaultRedisScript<T> s = new DefaultRedisScript<>();
            s.setScriptText(text);
            s.setResultType(type);
            return s;
        } catch (IOException e) {
            throw new IllegalStateException("cannot load lua script: " + path, e);
        }
    }

    /**
     * @return 0 ok, 1 occupied, 2 duplicate orderNo, -1 bad args
     */
    public long occupy(long screeningId, String orderNo, long expireAtMillis, int[] offsets) {
        List<String> keys =
                List.of(
                        RedisKeys.seatMap(screeningId),
                        RedisKeys.ORDER_EXPIRE,
                        RedisKeys.seatOwners(screeningId));
        List<String> args = new ArrayList<>();
        args.add(String.valueOf(expireAtMillis));
        args.add(orderNo);
        args.add(String.valueOf(offsets.length));
        for (int o : offsets) args.add(String.valueOf(o));
        Long r = redis.execute(occupyScript, keys, args.toArray());
        return r == null ? -1 : r;
    }

    public void release(long screeningId, String orderNo, int[] offsets) {
        List<String> keys =
                List.of(
                        RedisKeys.seatMap(screeningId),
                        RedisKeys.ORDER_EXPIRE,
                        RedisKeys.seatOwners(screeningId));
        List<String> args = new ArrayList<>();
        args.add(orderNo);
        args.add(String.valueOf(offsets.length));
        for (int o : offsets) args.add(String.valueOf(o));
        if (!Long.valueOf(0).equals(redis.execute(releaseScript, keys, args.toArray()))) {
            throw new IllegalStateException(
                    "Seat owner missing for occupied seat in screening " + screeningId);
        }
    }

    /** Force-set bits to 1 (used by reconcile when a PAID order lost its bit). */
    public boolean mark(long screeningId, String orderNo, int[] offsets) {
        List<String> keys =
                List.of(RedisKeys.seatMap(screeningId), RedisKeys.seatOwners(screeningId));
        List<String> args = new ArrayList<>();
        args.add(orderNo);
        for (int o : offsets) args.add(String.valueOf(o));
        return Long.valueOf(0).equals(redis.execute(markScript, keys, args.toArray()));
    }

    /**
     * @return {allowed(0/1), tokensLeft}
     */
    public long[] tryAcquire(String bucketKey, int capacity, int refillPerSec) {
        List<String> keys = List.of(bucketKey);
        List<?> res =
                redis.execute(
                        bucketScript, keys, String.valueOf(capacity), String.valueOf(refillPerSec));
        if (res == null || res.size() < 2) return new long[] {0, 0};
        return new long[] {((Number) res.get(0)).longValue(), ((Number) res.get(1)).longValue()};
    }

    public boolean consumeTicketToken(long screeningId, long userId) {
        return Boolean.TRUE.equals(redis.delete(RedisKeys.ticketToken(screeningId, userId)));
    }

    public byte[] seatBitmap(long screeningId) {
        byte[] key = RedisKeys.seatMap(screeningId).getBytes(StandardCharsets.UTF_8);
        byte[] raw =
                redis.execute(
                        (org.springframework.data.redis.core.RedisCallback<byte[]>)
                                conn -> conn.stringCommands().get(key));
        return raw == null ? new byte[0] : raw;
    }
}
