package com.gridticket.service;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;

@Service
public class RefundPolicy {

    private static final BigDecimal RATE_FREE = new BigDecimal("0.00");
    private static final BigDecimal RATE_TEN = new BigDecimal("0.10");
    private static final BigDecimal RATE_TWENTY = new BigDecimal("0.20");
    private static final long FREE_SECONDS = 24 * 3600;
    private static final long TEN_SECONDS = 2 * 3600;

    public Quote quote(BigDecimal amount, LocalDateTime startTime, LocalDateTime now) {
        if (amount == null || startTime == null || now == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "退票参数不完整");
        }
        long seconds = Duration.between(now, startTime).getSeconds();
        if (seconds <= 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "场次已开场，不可退票");
        }
        BigDecimal rate;
        if (seconds >= FREE_SECONDS) {
            rate = RATE_FREE;
        } else if (seconds >= TEN_SECONDS) {
            rate = RATE_TEN;
        } else {
            rate = RATE_TWENTY;
        }
        BigDecimal fee = amount.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal refundAmount = amount.subtract(fee).setScale(2, RoundingMode.HALF_UP);
        return new Quote(rate, fee, refundAmount);
    }

    public record Quote(BigDecimal feeRate, BigDecimal fee, BigDecimal refundAmount) {}
}
