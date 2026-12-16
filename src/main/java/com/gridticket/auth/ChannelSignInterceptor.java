package com.gridticket.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.common.TraceId;
import com.gridticket.domain.ChannelApp;
import com.gridticket.redis.RedisKeys;
import com.gridticket.service.ChannelAppService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Component
public class ChannelSignInterceptor implements HandlerInterceptor {

    public static final String ATTR_CHANNEL = "gridticket.channelApp";
    private static final long WINDOW_MILLIS = 5 * 60 * 1000L;

    private final ChannelAppService channelAppService;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public ChannelSignInterceptor(
            ChannelAppService channelAppService, StringRedisTemplate redis, ObjectMapper mapper) {
        this.channelAppService = channelAppService;
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        TraceId.set(UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        HttpServletRequest wrapped = request;
        byte[] bodyBytes;
        if (request instanceof CachedBodyRequestWrapper cached) {
            bodyBytes = cached.getCachedBody();
        } else {
            CachedBodyRequestWrapper fresh = new CachedBodyRequestWrapper(request);
            wrapped = fresh;
            bodyBytes = fresh.getCachedBody();
        }
        String appKey = wrapped.getHeader("X-App-Key");
        String timestamp = wrapped.getHeader("X-Timestamp");
        String nonce = wrapped.getHeader("X-Nonce");
        String sign = wrapped.getHeader("X-Sign");
        if (appKey == null || timestamp == null || nonce == null || sign == null) {
            return reject(response, "缺少签名头");
        }
        ChannelApp app = channelAppService.getByAppKey(appKey);
        if (app == null) {
            return reject(response, "未知 appKey");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return reject(response, "时间戳非法");
        }
        if (Math.abs(System.currentTimeMillis() - ts) > WINDOW_MILLIS) {
            return reject(response, "时间戳过期");
        }
        Boolean fresh =
                redis.opsForValue()
                        .setIfAbsent(
                                RedisKeys.nonce(appKey, nonce),
                                "1",
                                Duration.ofMillis(WINDOW_MILLIS));
        if (!Boolean.TRUE.equals(fresh)) {
            return reject(response, "nonce 重复(疑似重放)");
        }
        String bodyHash = sha256Hex(bodyBytes);
        String payload =
                wrapped.getMethod()
                        + "\n"
                        + wrapped.getRequestURI()
                        + "\n"
                        + bodyHash
                        + "\n"
                        + timestamp
                        + "\n"
                        + nonce;
        String expected = hmacSha256Hex(app.getAppSecret(), payload);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sign.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            return reject(response, "签名不匹配");
        }
        request.setAttribute(ATTR_CHANNEL, app);
        return true;
    }

    private boolean reject(HttpServletResponse response, String msg) throws Exception {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter()
                .write(mapper.writeValueAsString(Result.fail(ErrorCode.SIGN_INVALID, msg)));
        return false;
    }

    public static String sha256Hex(byte[] body) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(body == null ? new byte[0] : body));
    }

    public static String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
