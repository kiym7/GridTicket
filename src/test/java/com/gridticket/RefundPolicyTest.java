package com.gridticket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.service.RefundPolicy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

class RefundPolicyTest {

    private final RefundPolicy policy = new RefundPolicy();
    private final LocalDateTime now = LocalDateTime.of(2026, 1, 1, 12, 0);
    private final BigDecimal amount = new BigDecimal("49.90");

    @Test
    void freeWhenAtLeast24HoursBeforeStart() {
        RefundPolicy.Quote q = policy.quote(amount, now.plusHours(24), now);
        assertEquals(0, q.feeRate().compareTo(new BigDecimal("0.00")));
        assertEquals(0, q.fee().compareTo(new BigDecimal("0.00")));
        assertEquals(0, q.refundAmount().compareTo(new BigDecimal("49.90")));
    }

    @Test
    void tenPercentBetween2And24Hours() {
        RefundPolicy.Quote q = policy.quote(amount, now.plusHours(2), now);
        assertEquals(0, q.feeRate().compareTo(new BigDecimal("0.10")));
        assertEquals(0, q.fee().compareTo(new BigDecimal("4.99")));
        assertEquals(0, q.refundAmount().compareTo(new BigDecimal("44.91")));
    }

    @Test
    void twentyPercentWithin2Hours() {
        RefundPolicy.Quote q = policy.quote(amount, now.plusMinutes(30), now);
        assertEquals(0, q.feeRate().compareTo(new BigDecimal("0.20")));
        assertEquals(0, q.fee().compareTo(new BigDecimal("9.98")));
        assertEquals(0, q.refundAmount().compareTo(new BigDecimal("39.92")));
    }

    @Test
    void boundaryJustUnder24HoursUsesTenPercent() {
        RefundPolicy.Quote q = policy.quote(amount, now.plusHours(24).minusSeconds(1), now);
        assertEquals(0, q.feeRate().compareTo(new BigDecimal("0.10")));
    }

    @Test
    void roundingUsesHalfUp() {
        RefundPolicy.Quote q =
                policy.quote(new BigDecimal("49.99"), now.plusHours(3), now);
        assertEquals(0, q.fee().compareTo(new BigDecimal("5.00")));
        assertEquals(0, q.refundAmount().compareTo(new BigDecimal("44.99")));
    }

    @Test
    void startTimeOrAfterIsRejected() {
        BizException atStart =
                assertThrows(
                        BizException.class, () -> policy.quote(amount, now, now));
        assertEquals(ErrorCode.ORDER_STATUS_INVALID, atStart.getErrorCode());
        assertThrows(
                BizException.class, () -> policy.quote(amount, now.minusSeconds(1), now));
    }
}
