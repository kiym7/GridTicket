package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("reconcile_diff")
public class ReconcileDiff {
    @TableId(type = IdType.AUTO)
    private Long id;

    private LocalDate bizDate;
    private Long screeningId;
    private String orderNo;
    private String type;
    private String status;
    private String detail;
    private LocalDateTime createTime;
}
