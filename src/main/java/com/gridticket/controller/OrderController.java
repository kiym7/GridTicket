package com.gridticket.controller;

import com.gridticket.auth.UserHolder;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.redis.RedisKeys;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.OrderService;

import jakarta.validation.Valid;

import lombok.Data;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api")
@Validated
public class OrderController {

    private final OrderService orderService;
    private final SeatOps seatOps;
    private final StringRedisTemplate redis;

    @Value("${gridticket.order.ticket-token-ttl-seconds:300}")
    private long ticketTokenTtlSeconds;

    public OrderController(OrderService orderService, SeatOps seatOps, StringRedisTemplate redis) {
        this.orderService = orderService;
        this.seatOps = seatOps;
        this.redis = redis;
    }

    @PostMapping("/ticket/token")
    public Result<Map<String, Object>> ticketToken(@RequestBody TokenRequest req) {
        Long userId = UserHolder.get();
        String key = RedisKeys.ticketToken(req.getScreeningId(), userId);
        Boolean created =
                redis.opsForValue()
                        .setIfAbsent(key, "1", Duration.ofSeconds(ticketTokenTtlSeconds));
        return Result.ok(
                Map.of(
                        "screeningId",
                        req.getScreeningId(),
                        "expiresInSeconds",
                        ticketTokenTtlSeconds,
                        "granted",
                        Boolean.TRUE.equals(created)));
    }

    @PostMapping("/order")
    public Result<OrderVO> create(@Valid @RequestBody OrderCreateRequest req) {
        Long userId = UserHolder.get();
        boolean consumed = seatOps.consumeTicketToken(req.getScreeningId(), userId);
        if (!consumed) {
            throw new BizException(ErrorCode.NO_TICKET_TOKEN);
        }
        return Result.ok(orderService.create(req, userId, "APP"));
    }

    @GetMapping("/order/{orderNo}")
    public Result<OrderVO> get(@PathVariable String orderNo) {
        return Result.ok(orderService.get(orderNo, UserHolder.get()));
    }

    @GetMapping("/orders")
    public Result<java.util.List<OrderVO>> myOrders() {
        return Result.ok(orderService.listMine(UserHolder.get()));
    }

    @PostMapping("/order/{orderNo}/pay")
    public Result<OrderVO> pay(@PathVariable String orderNo) {
        return Result.ok(orderService.payMine(orderNo, UserHolder.get()));
    }

    @PostMapping("/order/{orderNo}/cancel")
    public Result<OrderVO> cancel(@PathVariable String orderNo) {
        return Result.ok(orderService.cancel(orderNo, UserHolder.get()));
    }

    @Data
    public static class TokenRequest {
        private Long screeningId;
    }
}
