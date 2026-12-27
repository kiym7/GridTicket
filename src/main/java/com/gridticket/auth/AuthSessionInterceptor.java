package com.gridticket.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.redis.RedisKeys;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

@Component
public class AuthSessionInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public AuthSessionInterceptor(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            auth = auth.substring(7);
        }
        String userId =
                auth == null || auth.isBlank()
                        ? null
                        : (String) redis.opsForHash().get(RedisKeys.authSession(auth), "userId");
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
        request.setAttribute(AuthAttributes.USER_ID, Long.parseLong(userId));
        return true;
    }
}
