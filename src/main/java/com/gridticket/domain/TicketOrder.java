package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("ticket_order")
public class TicketOrder {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String orderNo;
    private Long screeningId;
    private Long userId;
    private String channelCode;
    private String seatOffsets;
    private String seatLabels;
    private BigDecimal amount;
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime payTime;
    private String requestId;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
