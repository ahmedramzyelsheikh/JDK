package com.jdk.obs.payment;

import org.springframework.stereotype.Component;

/** Stands in for a remote payment provider; tests switch it off to see health turn DOWN. */
@Component
public class PaymentGateway {

    private volatile boolean reachable = true;

    public boolean isReachable() {
        return reachable;
    }

    public void setReachable(boolean reachable) {
        this.reachable = reachable;
    }
}
