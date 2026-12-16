package com.gridticket;

import static org.junit.jupiter.api.Assertions.*;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.OrderStatus;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.dto.SeatRef;
import com.gridticket.redis.RedisKeys;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.OrderService;
import com.gridticket.service.ReconcileService;
import com.gridticket.service.SeatReleaseService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Requires a dedicated demo schema and Redis instance; see README for environment variables. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "GRIDTICKET_RUN_ORDER_IT", matches = "true")
class OrderConsistencyTest {
    @Autowired OrderService orders;
    @Autowired ReconcileService reconcile;
    @Autowired JdbcTemplate db;
    @Autowired StringRedisTemplate redis;
    @Autowired TransactionTemplate transactions;
    @Autowired SeatReleaseService releases;
    @Autowired SeatOps seats;
    long screening;

    @BeforeEach
    void newScreening() {
        screening =
                transactions.execute(
                        tx -> {
                            db.update(
                                    "INSERT INTO screening(movie_id,hall_id,start_time,end_time,price) "
                                            + "VALUES(1,1,NOW()+INTERVAL 1 DAY,NOW()+INTERVAL 2 DAY,49.90)");
                            return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                        });
    }

    private OrderVO book() {
        SeatRef seat = new SeatRef();
        seat.setRow(1);
        seat.setCol(1);
        OrderCreateRequest request = new OrderCreateRequest();
        request.setScreeningId(screening);
        request.setSeats(List.of(seat));
        request.setRequestId(UUID.randomUUID().toString());
        return orders.create(request, 1L, "APP");
    }

    private boolean occupied() {
        return Boolean.TRUE.equals(redis.opsForValue().getBit(RedisKeys.seatMap(screening), 0));
    }

    @Test
    void rollingBackCancelKeepsOrderAndSeatAndDiscardsIntent() {
        String no = book().getOrderNo();
        transactions.executeWithoutResult(
                tx -> {
                    orders.cancel(no, 1L);
                    assertTrue(occupied());
                    assertEquals(
                            1,
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM seat_release_task WHERE order_no=?",
                                    Integer.class,
                                    no));
                    tx.setRollbackOnly();
                });
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        assertEquals(
                0,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_release_task WHERE order_no=?",
                        Integer.class,
                        no));
        assertTrue(occupied());
    }

    @Test
    void releaseFailureSurvivesCommitAndRetriesWithoutDuplicateEffects() {
        String no = book().getOrderNo();
        redis.opsForHash().delete(RedisKeys.seatOwners(screening), "0");
        orders.cancel(no, 1L);
        assertEquals(OrderStatus.CANCELLED, orders.requireOrder(no).getStatus());
        assertTrue(occupied());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_release_task WHERE order_no=? AND done_at IS NULL AND last_error IS NOT NULL",
                        Integer.class,
                        no));
        redis.opsForHash().put(RedisKeys.seatOwners(screening), "0", no);
        db.update("UPDATE seat_release_task SET next_attempt_at=NOW(6) WHERE order_no=?", no);
        releases.retryDue();
        orders.cancel(no, 1L);
        releases.retryDue();
        assertFalse(occupied());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_release_task WHERE order_no=? AND done_at IS NOT NULL",
                        Integer.class,
                        no));
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_occupy_log WHERE order_no=? AND action='RELEASE'",
                        Integer.class,
                        no));
    }

    @Test
    void replayOfCompletedReleaseKeepsLaterBuyersSeatAndDeadline() {
        String first = book().getOrderNo();
        orders.cancel(first, 1L);
        String second = book().getOrderNo();
        seats.release(screening, first, new int[] {0});
        assertTrue(occupied());
        assertEquals(second, redis.opsForHash().get(RedisKeys.seatOwners(screening), "0"));
        assertNotNull(redis.opsForZSet().score(RedisKeys.ORDER_EXPIRE, second));
    }

    @Test
    void reconciliationDuringUncommittedOrderKeepsReservation() {
        transactions.executeWithoutResult(
                tx -> {
                    book(); // Redis is visible; the MySQL order participates in this still-open
                    // transaction.
                    CompletableFuture.runAsync(() -> reconcile.run(LocalDate.now()))
                            .orTimeout(15, TimeUnit.SECONDS)
                            .join();
                    assertTrue(occupied(), "reconciliation cleared an in-flight reservation");
                    assertEquals(
                            ErrorCode.SEAT_OCCUPIED,
                            assertThrows(BizException.class, this::book).getErrorCode());
                });
        // Read the independently committed alert outside the booking's repeatable-read snapshot.
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM reconcile_diff WHERE screening_id=? "
                                + "AND type='ORPHAN_SEAT' AND status='OPEN'",
                        Integer.class,
                        screening));
        // The next scan sees the committed order.
        reconcile.run(LocalDate.now());
        assertTrue(occupied());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM reconcile_diff WHERE screening_id=? "
                                + "AND type='ORPHAN_SEAT' AND status='RESOLVED'",
                        Integer.class,
                        screening));
    }

    @Test
    void repeatedScansKeepUnverifiedSeatHeld() {
        redis.opsForValue().setBit(RedisKeys.seatMap(screening), 0, true);
        reconcile.run(LocalDate.now());
        reconcile.run(LocalDate.now());
        assertTrue(occupied());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM reconcile_diff WHERE screening_id=? "
                                + "AND type='ORPHAN_SEAT' AND status='OPEN'",
                        Integer.class,
                        screening));
    }

    @Test
    void cancelledOrderStaysCancelledWhenWorkerRunsAgain() {
        String no = book().getOrderNo();
        assertEquals(OrderStatus.CANCELLED, orders.cancel(no, 1L).getStatus());
        orders.expireOrder(no);
        assertThrows(BizException.class, () -> orders.pay(no));
        assertEquals(OrderStatus.CANCELLED, orders.requireOrder(no).getStatus());
        assertFalse(occupied());
    }

    @Test
    void paymentAtDeadlineFailsEvenBeforeWorkerAndExpiryReleasesOnce() {
        String no = book().getOrderNo();
        // DB clock has reached the deadline, but the queue score is still 15 minutes in the future.
        db.update("UPDATE ticket_order SET expire_at=NOW() WHERE order_no=?", no);
        assertEquals(
                ErrorCode.ORDER_STATUS_INVALID,
                assertThrows(BizException.class, () -> orders.payMine(no, 1L)).getErrorCode());
        assertThrows(
                BizException.class, () -> orders.pay(no)); // channel callback shares this method
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        assertNull(orders.requireOrder(no).getPayTime());
        assertTrue(occupied());
        orders.expireOrder(no);
        orders.expireOrder(no);
        assertEquals(OrderStatus.EXPIRED, orders.requireOrder(no).getStatus());
        assertFalse(occupied());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_occupy_log WHERE order_no=? AND action='RELEASE'",
                        Integer.class,
                        no));
    }

    @Test
    void prematureWakeupKeepsPendingOrderAndPaymentRemainsIdempotent() {
        String no = book().getOrderNo();
        redis.opsForZSet().add(RedisKeys.ORDER_EXPIRE, no, 1);
        orders.expireOrder(no);
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        Double score = redis.opsForZSet().score(RedisKeys.ORDER_EXPIRE, no);
        assertNotNull(score);
        assertTrue(score > System.currentTimeMillis());
        assertTrue(occupied());
        assertEquals(OrderStatus.PAID, orders.pay(no).getStatus());
        db.update("UPDATE ticket_order SET expire_at=NOW() WHERE order_no=?", no);
        assertEquals(OrderStatus.PAID, orders.payMine(no, 1L).getStatus());
        orders.expireOrder(no);
        assertTrue(occupied());
        assertNull(redis.opsForZSet().score(RedisKeys.ORDER_EXPIRE, no));
    }
}
