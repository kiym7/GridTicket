package com.gridticket.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.common.TraceId;
import com.gridticket.redis.RedisKeys;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
public class LoginInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public LoginInterceptor(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (TraceId.current() == null || request.getHeader("X-Trace-Id") == null) {
            TraceId.set(UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            auth = auth.substring(7);
        }
        String userId =
                auth == null || auth.isBlank()
                        ? null
                        : (String) redis.opsForHash().get(RedisKeys.loginToken(auth), "userId");
        if (userId == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter()
                    .write(
                            mapper.writeValueAsString(
                                    Result.fail(ErrorCode.SIGN_INVALID, "未登录或登录已过期")));
            return false;
        }
        UserHolder.set(Long.parseLong(userId));
        return true;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex) {
        UserHolder.clear();
        TraceId.clear();
    }
}
