package com.gridticket.controller;

import com.gridticket.auth.ChannelSignInterceptor;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.ChannelApp;
import com.gridticket.domain.TicketOrder;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.dto.RefundRequest;
import com.gridticket.dto.RefundVO;
import com.gridticket.dto.SeatMapVO;
import com.gridticket.service.OrderService;
import com.gridticket.service.RefundService;
import com.gridticket.service.ScreeningService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/openapi/v1")
public class OpenApiController {

    private final OrderService orderService;
    private final ScreeningService screeningService;
    private final RefundService refundService;

    public OpenApiController(
            OrderService orderService,
            ScreeningService screeningService,
            RefundService refundService) {
        this.orderService = orderService;
        this.screeningService = screeningService;
        this.refundService = refundService;
    }

    private ChannelApp channel(HttpServletRequest request) {
        ChannelApp app = (ChannelApp) request.getAttribute(ChannelSignInterceptor.ATTR_CHANNEL);
        if (app == null) {
            throw new BizException(ErrorCode.SIGN_INVALID);
        }
        return app;
    }

    @GetMapping("/screening/{id}/seats")
    public Result<SeatMapVO> seats(@PathVariable long id, HttpServletRequest request) {
        channel(request);
        return Result.ok(screeningService.seatMap(id));
    }

    @PostMapping("/order")
    public Result<OrderVO> create(
            @Valid @RequestBody OrderCreateRequest req, HttpServletRequest request) {
        ChannelApp app = channel(request);
        return Result.ok(orderService.create(req, req.getUserId(), app.getChannelCode()));
    }

    @PostMapping("/order/{orderNo}/notify")
    public Result<Map<String, Object>> notify(
            @PathVariable String orderNo, HttpServletRequest request) {
        ChannelApp app = channel(request);
        TicketOrder order = orderService.requireOrder(orderNo);
        if (!app.getChannelCode().equals(order.getChannelCode())) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        OrderVO vo = orderService.pay(orderNo);
        return Result.ok(Map.of("orderNo", vo.getOrderNo(), "status", vo.getStatus()));
    }

    @PostMapping("/order/{orderNo}/refund")
    public Result<RefundVO> refund(
            @PathVariable String orderNo,
            @Valid @RequestBody RefundRequest req,
            HttpServletRequest request) {
        ChannelApp app = channel(request);
        return Result.ok(refundService.refundByChannel(orderNo, app, req));
    }
}
