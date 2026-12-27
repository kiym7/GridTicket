package com.gridticket.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class OrderVO {
    private String orderNo;
    private Long screeningId;
    private String seatOffsets;
    private String seatLabels;
    private BigDecimal amount;
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime payTime;
    private long remainSeconds;
    private String refundNo;
    private BigDecimal refundFee;
    private BigDecimal refundAmount;
    private LocalDateTime refundTime;
}
