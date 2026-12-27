package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("refund_order")
public class RefundOrder {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String refundNo;
    private String orderNo;
    private String channelCode;
    private String requestId;
    private BigDecimal originalAmount;
    private BigDecimal feeRate;
    private BigDecimal fee;
    private BigDecimal refundAmount;
    private String reason;
    private LocalDateTime createTime;
}
