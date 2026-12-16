package com.gridticket.common;

import lombok.Data;

@Data
public class Result<T> {
    private int code;
    private String message;
    private T data;
    private String traceId;

    public static <T> Result<T> ok(T data) {
        Result<T> r = new Result<>();
        r.code = ErrorCode.OK.code();
        r.message = ErrorCode.OK.message();
        r.data = data;
        r.traceId = TraceId.current();
        return r;
    }

    public static <T> Result<T> fail(ErrorCode ec, String message) {
        Result<T> r = new Result<>();
        r.code = ec.code();
        r.message = message == null ? ec.message() : message;
        r.traceId = TraceId.current();
        return r;
    }
}
