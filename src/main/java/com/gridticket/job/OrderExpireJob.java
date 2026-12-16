package com.gridticket.job;

import com.gridticket.redis.RedisKeys;
import com.gridticket.service.OrderService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;

@Slf4j
@Component
public class OrderExpireJob {

    private final StringRedisTemplate redis;
    private final OrderService orderService;

    public OrderExpireJob(StringRedisTemplate redis, OrderService orderService) {
        this.redis = redis;
        this.orderService = orderService;
    }

    @Scheduled(fixedDelay = 1000)
    public void run() {
        long now = System.currentTimeMillis();
        Set<String> due = redis.opsForZSet().rangeByScore(RedisKeys.ORDER_EXPIRE, 0, now, 0, 100);
        if (due == null || due.isEmpty()) {
            return;
        }
        for (String orderNo : due) {
            try {
                orderService.expireOrder(orderNo);
            } catch (Exception e) {
                log.warn("expire order failed, orderNo={}", orderNo, e);
            }
        }
    }
}
