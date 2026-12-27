package com.gridticket.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.ChannelApp;
import com.gridticket.redis.RedisKeys;
import com.gridticket.service.MetricsService;
import com.gridticket.service.RedisRateLimiter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

@Component
public class ChannelQuotaInterceptor implements HandlerInterceptor {

    private final RedisRateLimiter rateLimiter;
    private final ObjectMapper mapper;
    private final MetricsService metrics;

    public ChannelQuotaInterceptor(
            RedisRateLimiter rateLimiter, ObjectMapper mapper, MetricsService metrics) {
        this.rateLimiter = rateLimiter;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        ChannelApp channel = (ChannelApp) request.getAttribute(ChannelSignInterceptor.ATTR_CHANNEL);
        if (channel == null) {
            return true;
        }
        int quota = channel.getQuotaPerSec() == null ? 50 : Math.max(1, channel.getQuotaPerSec());
        RedisRateLimiter.Result result =
                rateLimiter.tryAcquire(RedisKeys.channelQuota(channel.getAppKey()), quota, 1000);
        response.setHeader(
                "X-RateLimit-Remaining",
                String.valueOf(result.allowed() ? Math.max(0, result.remaining()) : 0));
        if (!result.allowed()) {
            metrics.quotaRejected();
            response.setStatus(429);
            long retrySeconds = Math.max(1, (result.retryAfterMs() + 999) / 1000);
            response.setHeader("Retry-After", String.valueOf(retrySeconds));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter()
                    .write(
                            mapper.writeValueAsString(
                                    Result.fail(ErrorCode.RATE_LIMITED, "渠道配额已用完，请稍后再试")));
            return false;
        }
        return true;
    }
}
