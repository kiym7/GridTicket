package com.gridticket.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class FinanceService {

    private final JdbcTemplate db;

    public FinanceService(JdbcTemplate db) {
        this.db = db;
    }

    public Map<String, Object> summary(LocalDate date) {
        LocalDate day = date == null ? LocalDate.now() : date;
        LocalDateTime start = day.atStartOfDay();
        LocalDateTime end = start.plusDays(1);

        Map<String, Object> paid =
                db.queryForMap(
                        """
                        SELECT COUNT(*) AS cnt, COALESCE(SUM(amount), 0) AS amt
                        FROM ticket_order
                        WHERE status IN ('PAID', 'REFUNDED')
                          AND pay_time >= ? AND pay_time < ?
                        """,
                        start,
                        end);
        Map<String, Object> refund =
                db.queryForMap(
                        """
                        SELECT COUNT(*) AS cnt,
                               COALESCE(SUM(refund_amount), 0) AS refund_amt,
                               COALESCE(SUM(fee), 0) AS fee_amt
                        FROM refund_order
                        WHERE create_time >= ? AND create_time < ?
                        """,
                        start,
                        end);

        BigDecimal paidAmount = decimal(paid.get("amt"));
        BigDecimal refundAmount = decimal(refund.get("refund_amt"));
        BigDecimal feeAmount = decimal(refund.get("fee_amt"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", day.toString());
        out.put("paidCount", number(paid.get("cnt")));
        out.put("paidAmount", paidAmount);
        out.put("refundCount", number(refund.get("cnt")));
        out.put("refundAmount", refundAmount);
        out.put("feeAmount", feeAmount);
        out.put("netAmount", paidAmount.subtract(refundAmount));
        return out;
    }

    private static long number(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }
}
