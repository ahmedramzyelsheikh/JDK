package com.jdk.obs.orders;

import java.math.BigDecimal;

public record Order(String id, String sku, int quantity, BigDecimal amount, Status status) {

    public enum Status { PLACED, SHIPPED }

    Order shipped() {
        return new Order(id, sku, quantity, amount, Status.SHIPPED);
    }
}
