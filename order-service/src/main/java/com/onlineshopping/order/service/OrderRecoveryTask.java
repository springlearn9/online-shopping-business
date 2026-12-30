package com.onlineshopping.order.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OrderRecoveryTask {
    private final OrderService orders;

    public OrderRecoveryTask(OrderService orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${app.recovery.interval-ms:1000}")
    public void recover() {
        orders.recoverPendingOrders();
    }
}
