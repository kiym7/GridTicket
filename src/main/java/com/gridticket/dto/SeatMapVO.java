package com.gridticket.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class SeatMapVO {
    private Long screeningId;
    private String movieTitle;
    private String hallName;
    private int rows;
    private int cols;
    private String occupiedHex;
    private BigDecimal price;
    private LocalDateTime startTime;
    private Integer status;
}
