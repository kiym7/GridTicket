package com.gridticket.redis;

public final class RedisKeys {
    public static final String ORDER_EXPIRE = "order:expire";
    public static final String CINEMA_GEO = "cinema:geo";

    private RedisKeys() {}

    public static String seatMap(long screeningId) {
        return "seat:map:" + screeningId;
    }

    public static String seatOwners(long screeningId) {
        return "seat:owners:" + screeningId;
    }

    public static String screeningMeta(long screeningId) {
        return "screening:meta:" + screeningId;
    }

    public static String screeningNull(long screeningId) {
        return "screening:null:" + screeningId;
    }

    public static String ticketToken(long screeningId, long userId) {
        return "ticket:token:" + screeningId + ":" + userId;
    }

    public static String channelBucket(String appKey) {
        return "bucket:channel:" + appKey;
    }

    public static String userBucket(long userId) {
        return "bucket:user:" + userId;
    }

    public static String nonce(String appKey, String nonce) {
        return "openapi:nonce:" + appKey + ":" + nonce;
    }

    public static String loginToken(String token) {
        return "login:token:" + token;
    }

    public static String channelApp(String appKey) {
        return "channel:app:" + appKey;
    }

    public static String cacheLock(String key) {
        return "lock:" + key;
    }
}
