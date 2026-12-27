package com.gridticket.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class RefundVO {
    private String refundNo;
    private String orderNo;
    private BigDecimal originalAmount;
    private BigDecimal feeRate;
    private BigDecimal fee;
    private BigDecimal refundAmount;
    private String status;
    private LocalDateTime createTime;
}
