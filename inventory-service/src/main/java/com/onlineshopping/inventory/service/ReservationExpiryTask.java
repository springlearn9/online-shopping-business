package com.onlineshopping.inventory.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ReservationExpiryTask {
    private final InventoryService inventory;

    public ReservationExpiryTask(InventoryService inventory) {
        this.inventory = inventory;
    }

    @Scheduled(fixedDelayString = "${app.reservations.expiry-check-interval-ms:1000}")
    public void expireReservations() {
        inventory.expireDueReservations();
    }
}
