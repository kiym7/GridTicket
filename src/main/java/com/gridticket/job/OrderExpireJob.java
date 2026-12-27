package com.gridticket.job;

import com.gridticket.service.OrderService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
public class OrderExpireJob {

    private final JdbcTemplate db;
    private final OrderService orderService;

    public OrderExpireJob(JdbcTemplate db, OrderService orderService) {
        this.db = db;
        this.orderService = orderService;
    }

    @Scheduled(fixedDelayString = "${gridticket.order.expire-poll-ms:1000}")
    public void run() {
        List<String> due =
                db.queryForList(
                        """
                        SELECT order_no FROM ticket_order
                        WHERE status='PENDING_PAY' AND expire_at <= NOW(6)
                        ORDER BY expire_at LIMIT 100
                        """,
                        String.class);
        for (String orderNo : due) {
            try {
                orderService.expireOrder(orderNo);
            } catch (Exception e) {
                log.warn("expire order failed, orderNo={}", orderNo, e);
            }
        }
    }
}
