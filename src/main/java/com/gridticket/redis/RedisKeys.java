package com.gridticket.redis;

public final class RedisKeys {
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

    public static String channelQuota(String appKey) {
        return "rate:channel:" + appKey;
    }

    public static String orderRateGlobal() {
        return "rate:order:global";
    }

    public static String orderRateScreening(long screeningId) {
        return "rate:order:screening:" + screeningId;
    }

    public static String orderRateUser(long userId) {
        return "rate:order:user:" + userId;
    }

    public static String orderRateChannel(String channelCode) {
        return "rate:order:channel:" + channelCode;
    }

    public static String orderInflightGlobal() {
        return "inflight:order:global";
    }

    public static String orderInflightScreening(long screeningId) {
        return "inflight:order:screening:" + screeningId;
    }

    public static String nonce(String appKey, String nonce) {
        return "openapi:nonce:" + appKey + ":" + nonce;
    }

    public static String authSession(String token) {
        return "auth:session:" + token;
    }

    public static String channelApp(String appKey) {
        return "channel:app:" + appKey;
    }
}
