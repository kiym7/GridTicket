package com.gridticket.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class ScreeningMeta {
    private Long screeningId;
    private Long movieId;
    private String movieTitle;
    private Long hallId;
    private String hallName;
    private Long cinemaId;
    private Integer rows;
    private Integer cols;
    private BigDecimal price;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Integer status;
}
