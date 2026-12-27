package com.gridticket.common;

public enum ErrorCode {
    OK(0, "ok"),
    BAD_REQUEST(1001, "参数错误"),
    NOT_FOUND(1004, "资源不存在"),
    METHOD_NOT_ALLOWED(1005, "请求方法不支持"),
    SEAT_OCCUPIED(2001, "座位已被占用"),
    ORDER_STATUS_INVALID(2003, "订单状态不允许此操作"),
    ORDER_NOT_FOUND(2004, "订单不存在"),
    SCREENING_NOT_FOUND(2005, "场次不存在"),
    IDEMPOTENCY_CONFLICT(2006, "幂等键已用于其他请求"),
    SIGN_INVALID(4003, "签名或鉴权失败"),
    RATE_LIMITED(4290, "请求过于频繁"),
    INTERNAL(5000, "服务内部错误");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }
}
