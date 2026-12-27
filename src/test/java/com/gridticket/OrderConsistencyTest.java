package com.gridticket;

import static org.junit.jupiter.api.Assertions.*;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.OrderStatus;
import com.gridticket.domain.ChannelApp;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.dto.RefundRequest;
import com.gridticket.dto.RefundVO;
import com.gridticket.dto.SeatRef;
import com.gridticket.redis.RedisKeys;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.OrderService;
import com.gridticket.service.ReconcileService;
import com.gridticket.service.RefundService;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
    @Autowired RefundService refunds;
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
        return book(1L, "APP");
    }

    private OrderVO book(Long userId, String channelCode) {
        SeatRef seat = new SeatRef();
        seat.setRow(1);
        seat.setCol(1);
        OrderCreateRequest request = new OrderCreateRequest();
        request.setScreeningId(screening);
        request.setSeats(List.of(seat));
        request.setRequestId(UUID.randomUUID().toString());
        return orders.create(request, userId, channelCode);
    }

    private String paidOrder() {
        String no = book().getOrderNo();
        orders.pay(no);
        assertEquals(OrderStatus.PAID, orders.requireOrder(no).getStatus());
        return no;
    }

    @Test
    void nonAdjacentSeatsAreRejected() {
        SeatRef a = new SeatRef();
        a.setRow(1);
        a.setCol(1);
        SeatRef b = new SeatRef();
        b.setRow(1);
        b.setCol(3);
        OrderCreateRequest request = new OrderCreateRequest();
        request.setScreeningId(screening);
        request.setSeats(List.of(a, b));
        request.setRequestId(UUID.randomUUID().toString());
        BizException ex =
                assertThrows(BizException.class, () -> orders.create(request, 1L, "APP"));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        assertFalse(occupied());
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
    void replayOfCompletedReleaseKeepsLaterBuyersSeat() {
        String first = book().getOrderNo();
        orders.cancel(first, 1L);
        String second = book().getOrderNo();
        seats.release(screening, first, new int[] {0});
        assertTrue(occupied());
        assertEquals(second, redis.opsForHash().get(RedisKeys.seatOwners(screening), "0"));
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(second).getStatus());
        assertNotNull(orders.requireOrder(second).getExpireAt());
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
        // DB clock has reached the deadline; the polling job / CAS still governs expiry.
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
    void expireBeforeDeadlineKeepsPendingOrderAndPaymentRemainsIdempotent() {
        String no = book().getOrderNo();
        orders.expireOrder(no);
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        assertTrue(occupied());
        assertEquals(OrderStatus.PAID, orders.pay(no).getStatus());
        db.update("UPDATE ticket_order SET expire_at=NOW() WHERE order_no=?", no);
        assertEquals(OrderStatus.PAID, orders.payMine(no, 1L).getStatus());
        orders.expireOrder(no);
        assertTrue(occupied());
    }

    @Test
    void releaseTaskBecomesDeadAfterMaxAttempts() {
        String no = book().getOrderNo();
        redis.opsForHash().delete(RedisKeys.seatOwners(screening), "0");
        orders.cancel(no, 1L);
        for (int i = 0; i < 10; i++) {
            db.update(
                    "UPDATE seat_release_task SET next_attempt_at=NOW(6) WHERE order_no=?",
                    no);
            releases.retryDue();
            Integer dead =
                    db.queryForObject(
                            "SELECT COUNT(*) FROM seat_release_task WHERE order_no=? AND dead_at IS NOT NULL",
                            Integer.class,
                            no);
            if (dead != null && dead == 1) {
                break;
            }
        }
        assertEquals(
                8,
                db.queryForObject(
                        "SELECT attempts FROM seat_release_task WHERE order_no=?",
                        Integer.class,
                        no));
        assertNotNull(
                db.queryForObject(
                        "SELECT dead_at FROM seat_release_task WHERE order_no=?",
                        java.sql.Timestamp.class,
                        no));
        assertTrue(occupied());
    }

    @Test
    void orderAfterScreeningStartIsRejected() {
        db.update(
                "UPDATE screening SET start_time=NOW()-INTERVAL 1 HOUR, end_time=NOW() WHERE id=?",
                screening);
        SeatRef seat = new SeatRef();
        seat.setRow(1);
        seat.setCol(1);
        OrderCreateRequest request = new OrderCreateRequest();
        request.setScreeningId(screening);
        request.setSeats(List.of(seat));
        request.setRequestId(UUID.randomUUID().toString());
        BizException ex =
                assertThrows(BizException.class, () -> orders.create(request, 1L, "APP"));
        assertEquals(ErrorCode.ORDER_STATUS_INVALID, ex.getErrorCode());
        assertFalse(occupied());
    }

    @Test
    void payAfterScreeningStartIsRejected() {
        String no = book().getOrderNo();
        db.update(
                "UPDATE screening SET start_time=NOW()-INTERVAL 1 HOUR, end_time=NOW() WHERE id=?",
                screening);
        BizException ex = assertThrows(BizException.class, () -> orders.pay(no));
        assertEquals(ErrorCode.ORDER_STATUS_INVALID, ex.getErrorCode());
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        assertTrue(occupied());
    }

    @Test
    void concurrentChannelRefundWithSameRequestReturnsSameRefund() throws Exception {
        String no = book(2L, "TUANGOU").getOrderNo();
        orders.pay(no);
        ChannelApp channel = new ChannelApp();
        channel.setChannelCode("TUANGOU");
        RefundRequest request = new RefundRequest();
        request.setRequestId("race-refund-" + UUID.randomUUID());
        request.setReason("race");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<RefundVO> first =
                    pool.submit(
                            () -> {
                                start.await();
                                return refunds.refundByChannel(no, channel, request);
                            });
            Future<RefundVO> second =
                    pool.submit(
                            () -> {
                                start.await();
                                return refunds.refundByChannel(no, channel, request);
                            });
            start.countDown();
            RefundVO a = first.get(10, TimeUnit.SECONDS);
            RefundVO b = second.get(10, TimeUnit.SECONDS);
            assertEquals(a.getRefundNo(), b.getRefundNo());
        } finally {
            pool.shutdownNow();
        }
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM refund_order WHERE order_no=?",
                        Integer.class,
                        no));
    }

    @Test
    void refundIsIdempotentAndReleasesSeatOnce() {
        db.update(
                "UPDATE screening SET start_time=NOW()+INTERVAL 2 DAY, end_time=NOW()+INTERVAL 3 DAY WHERE id=?",
                screening);
        String no = paidOrder();
        RefundVO first = refunds.refundByUser(no, 1L, new RefundRequest());
        assertEquals("REFUNDED", first.getStatus());
        assertEquals(0, first.getFee().compareTo(java.math.BigDecimal.ZERO));
        assertEquals(0, first.getRefundAmount().compareTo(first.getOriginalAmount()));
        assertEquals(OrderStatus.REFUNDED, orders.requireOrder(no).getStatus());
        assertFalse(occupied());

        RefundVO second = refunds.refundByUser(no, 1L, new RefundRequest());
        assertEquals(first.getRefundNo(), second.getRefundNo());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM refund_order WHERE order_no=?",
                        Integer.class,
                        no));
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM seat_occupy_log WHERE order_no=? AND action='RELEASE' AND result='REFUND'",
                        Integer.class,
                        no));
    }

    @Test
    void refundBeforePaymentIsRejected() {
        String no = book().getOrderNo();
        BizException ex =
                assertThrows(
                        BizException.class,
                        () -> refunds.refundByUser(no, 1L, new RefundRequest()));
        assertEquals(ErrorCode.ORDER_STATUS_INVALID, ex.getErrorCode());
        assertEquals(OrderStatus.PENDING_PAY, orders.requireOrder(no).getStatus());
        assertTrue(occupied());
    }

    @Test
    void refundAfterStartIsRejected() {
        String no = paidOrder();
        db.update(
                "UPDATE screening SET start_time=NOW()-INTERVAL 1 HOUR WHERE id=?",
                screening);
        BizException ex =
                assertThrows(
                        BizException.class,
                        () -> refunds.refundByUser(no, 1L, new RefundRequest()));
        assertEquals(ErrorCode.ORDER_STATUS_INVALID, ex.getErrorCode());
        assertEquals(OrderStatus.PAID, orders.requireOrder(no).getStatus());
        assertTrue(occupied());
    }

    @Test
    void channelRefundCreatesCallbackTaskAndIsIdempotentByRequestId() {
        String no = book(2L, "TUANGOU").getOrderNo();
        orders.pay(no);
        ChannelApp channel = new ChannelApp();
        channel.setChannelCode("TUANGOU");
        RefundRequest req = new RefundRequest();
        req.setRequestId("refund-req-" + UUID.randomUUID());
        req.setReason("plan changed");
        RefundVO first = refunds.refundByChannel(no, channel, req);
        RefundVO second = refunds.refundByChannel(no, channel, req);
        assertEquals(first.getRefundNo(), second.getRefundNo());
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM refund_order WHERE order_no=?",
                        Integer.class,
                        no));
        assertEquals(
                1,
                db.queryForObject(
                        "SELECT COUNT(*) FROM channel_notify_task WHERE order_no=? AND event_type='ORDER_REFUNDED'",
                        Integer.class,
                        no));
        assertFalse(occupied());
    }
}
