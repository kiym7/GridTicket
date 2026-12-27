package com.gridticket.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.Data;

import java.util.List;

@Data
public class OrderCreateRequest {
    @NotNull private Long screeningId;
    @NotEmpty @Valid private List<SeatRef> seats;

    @NotBlank
    @Size(max = 64)
    private String requestId;

    /** only used by /openapi (channel side); the app side takes it from the login token */
    private Long userId;
}
