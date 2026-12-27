package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("channel_notify_task")
public class ChannelNotifyTask {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;
    private String orderNo;
    private String channelCode;
    private String eventType;
    private String payload;
    private String targetUrl;
    private String status;
    private Integer attempts;
    private LocalDateTime nextAttemptAt;
    private String lastError;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
