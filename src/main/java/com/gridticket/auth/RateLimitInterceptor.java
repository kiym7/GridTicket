package com.gridticket.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.ChannelApp;
import com.gridticket.redis.RedisKeys;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.MetricsService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final int USER_CAPACITY = 20;
    private static final int USER_RATE = 20;

    private final SeatOps seatOps;
    private final ObjectMapper mapper;
    private final MetricsService metrics;

    public RateLimitInterceptor(SeatOps seatOps, ObjectMapper mapper, MetricsService metrics) {
        this.seatOps = seatOps;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String bucketKey;
        int capacity;
        int rate;
        ChannelApp channel = (ChannelApp) request.getAttribute(ChannelSignInterceptor.ATTR_CHANNEL);
        if (channel != null) {
            bucketKey = RedisKeys.channelBucket(channel.getAppKey());
            capacity = channel.getQuotaPerSec();
            rate = channel.getQuotaPerSec();
        } else {
            Long userId = UserHolder.get();
            bucketKey =
                    userId != null
                            ? RedisKeys.userBucket(userId)
                            : RedisKeys.userBucket(-Math.abs(request.getRemoteAddr().hashCode()));
            capacity = USER_CAPACITY;
            rate = USER_RATE;
        }
        long[] res = seatOps.tryAcquire(bucketKey, capacity, rate);
        response.setHeader("X-RateLimit-Remaining", String.valueOf(res[1]));
        if (res[0] != 1L) {
            metrics.rateLimited();
            response.setStatus(429);
            response.setHeader("Retry-After", "1");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter()
                    .write(
                            mapper.writeValueAsString(
                                    Result.fail(ErrorCode.RATE_LIMITED, "请求过于频繁,请稍后再试")));
            return false;
        }
        return true;
    }
}
