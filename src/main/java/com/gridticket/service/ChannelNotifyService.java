package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.auth.ChannelSignInterceptor;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.ChannelApp;
import com.gridticket.domain.ChannelNotifyTask;
import com.gridticket.domain.RefundOrder;
import com.gridticket.domain.TicketOrder;
import com.gridticket.mapper.ChannelAppMapper;
import com.gridticket.mapper.ChannelNotifyTaskMapper;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
public class ChannelNotifyService {

    public static final String EVENT_ORDER_REFUNDED = "ORDER_REFUNDED";
    private static final int MAX_ERROR_LENGTH = 255;

    private final JdbcTemplate db;
    private final ChannelNotifyTaskMapper taskMapper;
    private final ChannelAppMapper channelAppMapper;
    private final ObjectMapper om;
    private final MetricsService metrics;
    private final RestClient restClient;
    private final int maxAttempts;
    private final long maxBackoffSeconds;

    public ChannelNotifyService(
            JdbcTemplate db,
            ChannelNotifyTaskMapper taskMapper,
            ChannelAppMapper channelAppMapper,
            ObjectMapper om,
            MetricsService metrics,
            @Value("${gridticket.notify.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${gridticket.notify.read-timeout-ms:2000}") int readTimeoutMs,
            @Value("${gridticket.notify.max-attempts:8}") int maxAttempts,
            @Value("${gridticket.notify.max-backoff-seconds:300}") long maxBackoffSeconds) {
        this.db = db;
        this.taskMapper = taskMapper;
        this.channelAppMapper = channelAppMapper;
        this.om = om;
        this.metrics = metrics;
        this.maxAttempts = maxAttempts;
        this.maxBackoffSeconds = maxBackoffSeconds;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public void enqueueRefund(
            TicketOrder order, RefundOrder refund, ChannelApp channel, LocalDateTime occurredAt) {
        if (channel == null
                || channel.getNotifyUrl() == null
                || channel.getNotifyUrl().isBlank()) {
            return;
        }
        String eventId = refund.getRefundNo() + ":" + EVENT_ORDER_REFUNDED;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId);
        payload.put("eventType", EVENT_ORDER_REFUNDED);
        payload.put("orderNo", order.getOrderNo());
        payload.put("refundNo", refund.getRefundNo());
        payload.put("channelCode", order.getChannelCode());
        payload.put("originalAmount", refund.getOriginalAmount());
        payload.put("fee", refund.getFee());
        payload.put("refundAmount", refund.getRefundAmount());
        payload.put("occurredAt", occurredAt == null ? null : occurredAt.toString());

        String body;
        try {
            body = om.writeValueAsString(payload);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL, "回调任务生成失败");
        }

        ChannelNotifyTask task = new ChannelNotifyTask();
        task.setEventId(eventId);
        task.setOrderNo(order.getOrderNo());
        task.setChannelCode(order.getChannelCode());
        task.setEventType(EVENT_ORDER_REFUNDED);
        task.setPayload(body);
        task.setTargetUrl(channel.getNotifyUrl());
        task.setStatus("PENDING");
        task.setAttempts(0);
        task.setNextAttemptAt(occurredAt == null ? LocalDateTime.now() : occurredAt);
        task.setCreateTime(occurredAt == null ? LocalDateTime.now() : occurredAt);
        task.setUpdateTime(occurredAt == null ? LocalDateTime.now() : occurredAt);
        taskMapper.insert(task);
    }

    public List<ChannelNotifyTask> recent(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return taskMapper.selectList(
                Wrappers.<ChannelNotifyTask>lambdaQuery()
                        .orderByDesc(ChannelNotifyTask::getId)
                        .last("limit " + n));
    }

    @Scheduled(fixedDelayString = "${gridticket.notify.poll-ms:1000}")
    public void deliverDue() {
        List<Long> ids =
                db.queryForList(
                        """
                        SELECT id FROM channel_notify_task
                        WHERE (status='PENDING' OR status='SENDING')
                          AND next_attempt_at <= NOW(6)
                        ORDER BY next_attempt_at, id
                        LIMIT 50
                        """,
                        Long.class);
        for (Long id : ids) {
            try {
                deliver(id);
            } catch (Exception e) {
                log.warn("channel notify failed, taskId={}", id, e);
            }
        }
    }

    private void deliver(long id) {
        int claimed =
                db.update(
                        """
                        UPDATE channel_notify_task
                        SET status='SENDING', attempts=attempts+1,
                            next_attempt_at=TIMESTAMPADD(SECOND, 60, NOW(6)),
                            update_time=NOW(6)
                        WHERE id=?
                          AND (status='PENDING' OR status='SENDING')
                          AND next_attempt_at <= NOW(6)
                        """,
                        id);
        if (claimed == 0) {
            return;
        }
        ChannelNotifyTask task = taskMapper.selectById(id);
        if (task == null) {
            return;
        }
        ChannelApp app =
                channelAppMapper.selectOne(
                        Wrappers.<ChannelApp>lambdaQuery()
                                .eq(ChannelApp::getChannelCode, task.getChannelCode()));
        if (app == null || app.getAppSecret() == null || app.getAppSecret().isBlank()) {
            markDead(task, "channel app not found or secret missing");
            return;
        }
        try {
            URI uri = URI.create(task.getTargetUrl());
            String path =
                    uri.getRawPath() == null || uri.getRawPath().isBlank()
                            ? "/"
                            : uri.getRawPath();
            String ts = String.valueOf(System.currentTimeMillis());
            String nonce = UUID.randomUUID().toString().replace("-", "");
            String body = task.getPayload();
            String sign =
                    ChannelSignInterceptor.hmacSha256Hex(
                            app.getAppSecret(),
                            "POST\n"
                                    + path
                                    + "\n"
                                    + ChannelSignInterceptor.sha256Hex(
                                            body.getBytes(StandardCharsets.UTF_8))
                                    + "\n"
                                    + ts
                                    + "\n"
                                    + nonce);
            ResponseEntity<Void> response =
                    restClient
                            .post()
                            .uri(uri)
                            .header("X-App-Key", app.getAppKey())
                            .header("X-Event-Id", task.getEventId())
                            .header("X-Timestamp", ts)
                            .header("X-Nonce", nonce)
                            .header("X-Sign", sign)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(body.getBytes(StandardCharsets.UTF_8))
                            .retrieve()
                            .toBodilessEntity();
            if (response.getStatusCode().is2xxSuccessful()) {
                db.update(
                        """
                        UPDATE channel_notify_task
                        SET status='DONE', last_error=NULL, next_attempt_at=NOW(6), update_time=NOW(6)
                        WHERE id=?
                        """,
                        id);
                metrics.notifyDone();
            } else {
                retryOrDead(task, "HTTP " + response.getStatusCode().value());
            }
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String error = "HTTP " + status + " " + e.getStatusText();
            if (status == 408 || status == 429 || status >= 500) {
                retryOrDead(task, error);
            } else {
                markDead(task, error);
            }
        } catch (ResourceAccessException e) {
            retryOrDead(task, e.toString());
        } catch (Exception e) {
            retryOrDead(task, e.toString());
        }
    }

    private void retryOrDead(ChannelNotifyTask task, String error) {
        int attempts = task.getAttempts() == null ? 1 : task.getAttempts();
        String message = truncate(error);
        if (attempts >= maxAttempts) {
            markDead(task, message);
            return;
        }
        long delay = Math.min(maxBackoffSeconds, 1L << Math.min(attempts, 20));
        db.update(
                """
                UPDATE channel_notify_task
                SET status='PENDING',
                    next_attempt_at=TIMESTAMPADD(SECOND, ?, NOW(6)),
                    last_error=?,
                    update_time=NOW(6)
                WHERE id=?
                """,
                delay,
                message,
                task.getId());
        metrics.notifyRetry();
    }

    private void markDead(ChannelNotifyTask task, String error) {
        db.update(
                """
                UPDATE channel_notify_task
                SET status='DEAD', last_error=?, update_time=NOW(6)
                WHERE id=?
                """,
                truncate(error),
                task.getId());
        metrics.notifyDead();
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH);
    }
}
