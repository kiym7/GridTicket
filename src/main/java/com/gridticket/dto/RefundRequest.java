package com.gridticket.dto;

import jakarta.validation.constraints.Size;

import lombok.Data;

@Data
public class RefundRequest {
    @Size(max = 64)
    private String requestId;

    @Size(max = 128)
    private String reason;
}
