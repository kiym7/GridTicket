package com.gridticket.controller;

import com.gridticket.auth.AuthAttributes;
import com.gridticket.common.Result;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.service.OrderService;

import jakarta.validation.Valid;

import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@Validated
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/order")
    public Result<OrderVO> create(
            @Valid @RequestBody OrderCreateRequest req,
            @RequestAttribute(AuthAttributes.USER_ID) Long userId) {
        return Result.ok(orderService.create(req, userId, "APP"));
    }

    @GetMapping("/order/{orderNo}")
    public Result<OrderVO> get(
            @PathVariable String orderNo,
            @RequestAttribute(AuthAttributes.USER_ID) Long userId) {
        return Result.ok(orderService.get(orderNo, userId));
    }

    @GetMapping("/orders")
    public Result<java.util.List<OrderVO>> myOrders(
            @RequestAttribute(AuthAttributes.USER_ID) Long userId) {
        return Result.ok(orderService.listMine(userId));
    }

    @PostMapping("/order/{orderNo}/pay")
    public Result<OrderVO> pay(
            @PathVariable String orderNo,
            @RequestAttribute(AuthAttributes.USER_ID) Long userId) {
        return Result.ok(orderService.payMine(orderNo, userId));
    }

    @PostMapping("/order/{orderNo}/cancel")
    public Result<OrderVO> cancel(
            @PathVariable String orderNo,
            @RequestAttribute(AuthAttributes.USER_ID) Long userId) {
        return Result.ok(orderService.cancel(orderNo, userId));
    }
}
