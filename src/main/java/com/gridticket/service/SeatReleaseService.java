package com.gridticket.service;

import com.gridticket.domain.TicketOrder;
import com.gridticket.redis.SeatOps;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class SeatReleaseService {
    private final JdbcTemplate db;
    private final SeatOps seats;
    private final MetricsService metrics;
    private final TransactionTemplate delivery;

    @Value("${gridticket.release.max-attempts:8}")
    private int maxAttempts = 8;

    public SeatReleaseService(
            JdbcTemplate db,
            SeatOps seats,
            PlatformTransactionManager manager,
            MetricsService metrics) {
        this.db = db;
        this.seats = seats;
        this.metrics = metrics;
        this.delivery = new TransactionTemplate(manager);
        this.delivery.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Called only by the transaction that won the order state transition. */
    public void enqueue(TicketOrder order, String reason) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Seat release must be enqueued in the order transaction");
        }
        String no = order.getOrderNo();
        db.update(
                "INSERT INTO seat_release_task(order_no,screening_id,seat_offsets,reason) VALUES(?,?,?,?)",
                no,
                order.getScreeningId(),
                order.getSeatOffsets(),
                reason);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deliver(no);
                    }
                });
    }

    @Scheduled(fixedDelayString = "${gridticket.release.poll-ms:1000}")
    public void retryDue() {
        List<String> due =
                db.queryForList(
                        """
                SELECT order_no FROM seat_release_task
                WHERE done_at IS NULL AND dead_at IS NULL AND next_attempt_at <= NOW(6)
                ORDER BY next_attempt_at, order_no LIMIT 100
                """,
                        String.class);
        due.forEach(this::deliver);
    }

    public List<Map<String, Object>> recent(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return db.queryForList(
                """
                SELECT order_no,screening_id,seat_offsets,reason,attempts,
                       next_attempt_at,done_at,dead_at,last_error
                FROM seat_release_task
                ORDER BY (dead_at IS NOT NULL) DESC,
                         (done_at IS NULL) DESC,
                         next_attempt_at DESC LIMIT
                """
                        + n);
    }

    private record Task(long screeningId, String offsets, String reason, int attempts) {}

    private void deliver(String no) {
        try {
            delivery.executeWithoutResult(
                    tx -> {
                        List<Task> rows =
                                db.query(
                                        """
                        SELECT screening_id,seat_offsets,reason,attempts FROM seat_release_task
                        WHERE order_no=? AND done_at IS NULL AND dead_at IS NULL
                          AND next_attempt_at <= NOW(6) FOR UPDATE SKIP LOCKED
                        """,
                                        (rs, i) ->
                                                new Task(
                                                        rs.getLong(1),
                                                        rs.getString(2),
                                                        rs.getString(3),
                                                        rs.getInt(4)),
                                        no);
                        if (rows.isEmpty()) return;
                        Task task = rows.getFirst();
                        try {
                            seats.release(
                                    task.screeningId(),
                                    no,
                                    OrderService.parseOffsets(task.offsets()));
                        } catch (RuntimeException e) {
                            recordFailure(no, task, e);
                            return;
                        }
                        db.update(
                                "INSERT INTO seat_occupy_log(screening_id,order_no,seat_offsets,action,result) VALUES(?,?,?,'RELEASE',?)",
                                task.screeningId(),
                                no,
                                task.offsets(),
                                task.reason());
                        db.update(
                                "UPDATE seat_release_task SET done_at=NOW(6), attempts=attempts+1, last_error=NULL WHERE order_no=?",
                                no);
                        metrics.releaseDone();
                    });
        } catch (RuntimeException e) {
            // The committed task survives a failed acknowledgement and will be picked up again.
            log.warn("Seat release task {} remains pending", no, e);
        }
    }

    private void recordFailure(String no, Task task, RuntimeException e) {
        int nextAttempts = task.attempts() + 1;
        if (nextAttempts >= maxAttempts) {
            db.update(
                    """
                    UPDATE seat_release_task
                    SET attempts=?, last_error=LEFT(?,255), dead_at=NOW(6)
                    WHERE order_no=?
                    """,
                    nextAttempts,
                    e.toString(),
                    no);
            metrics.releaseDead();
            log.error(
                    "Seat release dead-lettered for {} after {} attempts: {}",
                    no,
                    nextAttempts,
                    e.toString());
            return;
        }
        db.update(
                """
                UPDATE seat_release_task
                SET next_attempt_at=TIMESTAMPADD(SECOND, 1 << LEAST(attempts,6), NOW(6)),
                    attempts=attempts+1,
                    last_error=LEFT(?,255)
                WHERE order_no=?
                """,
                e.toString(),
                no);
        metrics.releaseRetry();
    }
}
