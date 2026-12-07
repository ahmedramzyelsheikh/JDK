package com.jdk.micro.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.jdk.micro.saga.OrderSaga.Result;
import com.jdk.micro.saga.OrderSaga.Step;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrderSagaTest {

    /** Fake "services" with state, so we can see that compensation really undoes the work. */
    final Map<String, Integer> stock = new HashMap<>(Map.of("PEN", 10));
    final Map<String, String> payments = new HashMap<>();
    final Map<String, String> shipments = new HashMap<>();

    Step reserveStock() {
        return new Step() {
            public String name() { return "inventory: reserve 2 PEN"; }
            public void execute(String id) { stock.merge("PEN", -2, Integer::sum); }
            public void compensate(String id) { stock.merge("PEN", 2, Integer::sum); }
        };
    }

    Step chargePayment(boolean cardDeclined) {
        return new Step() {
            public String name() { return "payment: charge card"; }
            public void execute(String id) {
                if (cardDeclined) {
                    throw new IllegalStateException("card declined");
                }
                payments.put(id, "CHARGED");
            }
            public void compensate(String id) { payments.put(id, "REFUNDED"); }
        };
    }

    Step createShipment(boolean courierDown) {
        return new Step() {
            public String name() { return "shipping: create shipment"; }
            public void execute(String id) {
                if (courierDown) {
                    throw new IllegalStateException("courier API unavailable");
                }
                shipments.put(id, "CREATED");
            }
            public void compensate(String id) { shipments.remove(id); }
        };
    }

    @Test
    void happyPathCompletesEveryStep() {
        Result result = new OrderSaga(List.of(reserveStock(), chargePayment(false), createShipment(false))).run("ORD-1");

        assertThat(result.completed()).isTrue();
        assertThat(stock).containsEntry("PEN", 8);
        assertThat(payments).containsEntry("ORD-1", "CHARGED");
        assertThat(shipments).containsKey("ORD-1");
    }

    @Test
    void paymentFailureReleasesTheReservedStock() {
        Result result = new OrderSaga(List.of(reserveStock(), chargePayment(true), createShipment(false))).run("ORD-2");

        assertThat(result.completed()).isFalse();
        assertThat(result.log()).containsExactly(
                "✔ inventory: reserve 2 PEN",
                "✖ payment: charge card: card declined",
                "↩ compensate inventory: reserve 2 PEN");
        assertThat(stock).containsEntry("PEN", 10);                       // back to the original state
        assertThat(payments).doesNotContainKey("ORD-2");
    }

    @Test
    void shippingFailureRefundsAndReleasesInReverseOrder() {
        Result result = new OrderSaga(List.of(reserveStock(), chargePayment(false), createShipment(true))).run("ORD-3");

        assertThat(result.log()).endsWith("↩ compensate payment: charge card", "↩ compensate inventory: reserve 2 PEN");
        assertThat(payments).containsEntry("ORD-3", "REFUNDED");
        assertThat(stock).containsEntry("PEN", 10);
    }
}
