package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

@Data
@TableName("channel_app")
public class ChannelApp {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String channelCode;
    private String appKey;
    private String appSecret;
    private Integer quotaPerSec;
    private String notifyUrl;
    private Integer status;
}
