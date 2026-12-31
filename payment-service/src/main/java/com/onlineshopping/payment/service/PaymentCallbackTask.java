package com.onlineshopping.payment.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PaymentCallbackTask {
    private final PaymentCallbackWorker callbacks;

    public PaymentCallbackTask(PaymentCallbackWorker callbacks) {
        this.callbacks = callbacks;
    }

    @Scheduled(fixedDelayString = "${app.recovery.interval-ms:2000}")
    public void retryPending() {
        callbacks.retryPending();
    }
}
