package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("seat_occupy_log")
public class SeatOccupyLog {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long screeningId;
    private String orderNo;
    private String seatOffsets;
    private String action;
    private String result;
    private LocalDateTime createTime;
}
