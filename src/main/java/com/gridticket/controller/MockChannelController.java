package com.gridticket.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.auth.ChannelSignInterceptor;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.ChannelApp;
import com.gridticket.service.ChannelAppService;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Local demo receiver for outbound channel callbacks. Production channels use their own endpoint.
 */
@RestController
@RequestMapping("/internal/mock-channel")
public class MockChannelController {

    private static final int MAX_EVENTS = 50;
    private static final long WINDOW_MILLIS = 5 * 60 * 1000L;

    private final ChannelAppService channelApps;
    private final ObjectMapper om;
    private final Deque<Map<String, Object>> received = new ConcurrentLinkedDeque<>();

    public MockChannelController(ChannelAppService channelApps, ObjectMapper om) {
        this.channelApps = channelApps;
        this.om = om;
    }

    @PostMapping("/notify")
    public ResponseEntity<Result<Map<String, Object>>> notify(
            @RequestBody(required = false) String body,
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Event-Id", required = false) String eventId,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Nonce", required = false) String nonce,
            @RequestHeader(value = "X-Sign", required = false) String sign,
            HttpServletRequest request) {
        String rawBody = body == null ? "" : body;
        if (appKey == null
                || eventId == null
                || timestamp == null
                || nonce == null
                || sign == null) {
            return reject("缺少回调签名头");
        }
        ChannelApp app = channelApps.getByAppKey(appKey);
        if (app == null) {
            return reject("未知 appKey");
        }
        try {
            long ts = Long.parseLong(timestamp);
            if (Math.abs(System.currentTimeMillis() - ts) > WINDOW_MILLIS) {
                return reject("时间戳过期");
            }
            String payload =
                    "POST\n"
                            + request.getRequestURI()
                            + "\n"
                            + ChannelSignInterceptor.sha256Hex(
                                    rawBody.getBytes(StandardCharsets.UTF_8))
                            + "\n"
                            + timestamp
                            + "\n"
                            + nonce;
            String expected =
                    ChannelSignInterceptor.hmacSha256Hex(app.getAppSecret(), payload);
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    sign.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
                return reject("签名不匹配");
            }
        } catch (Exception e) {
            return reject("回调验签失败");
        }

        try {
            Map<String, Object> event =
                    om.readValue(rawBody, new TypeReference<Map<String, Object>>() {});
            if (!eventId.equals(event.get("eventId"))) {
                return reject("eventId 不匹配");
            }
            Map<String, Object> stored = new LinkedHashMap<>(event);
            stored.put("receivedAt", LocalDateTime.now().toString());
            received.addFirst(stored);
            while (received.size() > MAX_EVENTS) {
                received.pollLast();
            }
            return ResponseEntity.ok(Result.ok(Map.of("received", true)));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Result.fail(ErrorCode.BAD_REQUEST, "回调请求体不是合法 JSON"));
        }
    }

    @GetMapping("/received")
    public Result<List<Map<String, Object>>> received(
            @RequestParam(defaultValue = "20") int limit) {
        int n = Math.max(1, Math.min(limit, MAX_EVENTS));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> event : received) {
            if (out.size() >= n) {
                break;
            }
            out.add(event);
        }
        return Result.ok(out);
    }

    private ResponseEntity<Result<Map<String, Object>>> reject(String message) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Result.fail(ErrorCode.SIGN_INVALID, message));
    }
}
