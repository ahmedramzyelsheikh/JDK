package com.jdk.obs.payment;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Custom health check. The bean name minus "HealthIndicator" is the component name: "paymentGateway".
 * It is part of the READINESS group (stop sending traffic) but not LIVENESS (don't restart the pod
 * because a dependency is down: a restart would not fix the payment provider).
 */
@Component
class PaymentGatewayHealthIndicator implements HealthIndicator {

    private final PaymentGateway gateway;

    PaymentGatewayHealthIndicator(PaymentGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public Health health() {
        return gateway.isReachable()
                ? Health.up().withDetail("provider", "acme-pay").build()
                : Health.down().withDetail("provider", "acme-pay").withDetail("error", "connection refused").build();
    }
}
