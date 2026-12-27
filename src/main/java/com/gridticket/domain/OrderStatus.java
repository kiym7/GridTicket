package com.gridticket.domain;

public final class OrderStatus {
    public static final String PENDING_PAY = "PENDING_PAY";
    public static final String PAID = "PAID";
    public static final String CANCELLED = "CANCELLED";
    public static final String EXPIRED = "EXPIRED";
    public static final String REFUNDED = "REFUNDED";

    private OrderStatus() {}
}
