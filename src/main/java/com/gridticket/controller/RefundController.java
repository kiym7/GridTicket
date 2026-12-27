package com.gridticket.controller;

import com.gridticket.auth.AuthAttributes;
import com.gridticket.common.Result;
import com.gridticket.dto.RefundRequest;
import com.gridticket.dto.RefundVO;
import com.gridticket.service.RefundService;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class RefundController {

    private final RefundService refundService;

    public RefundController(RefundService refundService) {
        this.refundService = refundService;
    }

    @PostMapping("/order/{orderNo}/refund")
    public Result<RefundVO> refund(
            @PathVariable String orderNo,
            @RequestAttribute(AuthAttributes.USER_ID) Long userId,
            @Valid @RequestBody(required = false) RefundRequest req) {
        return Result.ok(refundService.refundByUser(orderNo, userId, req));
    }
}
