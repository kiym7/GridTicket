package com.gridticket.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

@Data
@TableName("hall")
public class Hall {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long cinemaId;
    private String name;
    private Integer rowCount;
    private Integer colCount;
}
