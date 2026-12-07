package com.jdk.obs.orders;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Shows the three kinds of instrumentation:
 * <ul>
 *   <li>METRICS with Micrometer: a counter, a gauge and a distribution summary</li>
 *   <li>an OBSERVATION: one piece of code that produces a timer metric AND a trace span</li>
 *   <li>LOGS with key-value pairs that structured logging turns into JSON fields</li>
 * </ul>
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    /** Tag values must come from a small, fixed set: a client-supplied value could create millions of time series. */
    private static final Set<String> KNOWN_CHANNELS = Set.of("web", "mobile", "partner");

    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final AtomicInteger pending = new AtomicInteger();          // the gauge reads this; keep a strong reference
    private final MeterRegistry meters;
    private final ObservationRegistry observations;
    private final DistributionSummary amounts;

    public OrderService(MeterRegistry meters, ObservationRegistry observations) {
        this.meters = meters;
        this.observations = observations;
        meters.gauge("orders.pending", pending);                        // current value, can go up and down
        this.amounts = DistributionSummary.builder("orders.amount")    // distribution of values (count, sum, max)
                .description("Order totals")
                .baseUnit("EUR")
                .register(meters);
    }

    public Order place(String rawChannel, String sku, int quantity, BigDecimal unitPrice) {
        String channel = KNOWN_CHANNELS.contains(rawChannel) ? rawChannel : "other";

        return Observation.createNotStarted("orders.place", observations)
                .contextualName("place order")                          // span name
                .lowCardinalityKeyValue("channel", channel)            // metric tag AND span attribute
                .highCardinalityKeyValue("sku", sku)                   // span attribute ONLY (never a metric tag)
                .observe(() -> {
                    if (quantity <= 0) {
                        meters.counter("orders.rejected", "reason", "invalid-quantity").increment();
                        throw new IllegalArgumentException("quantity must be positive");
                    }
                    BigDecimal amount = unitPrice.multiply(BigDecimal.valueOf(quantity));
                    Order order = new Order(UUID.randomUUID().toString(), sku, quantity, amount, Order.Status.PLACED);
                    orders.put(order.id(), order);

                    Counter.builder("orders.placed")                    // monotonic count; builder returns the existing meter
                            .description("Orders accepted")
                            .tag("channel", channel)
                            .register(meters)
                            .increment();
                    amounts.record(amount.doubleValue());
                    pending.incrementAndGet();

                    log.atInfo()                                       // SLF4J 2 fluent API: key-values become JSON fields
                            .addKeyValue("orderId", order.id())
                            .addKeyValue("channel", channel)
                            .addKeyValue("amount", amount)
                            .log("order placed");
                    return order;
                });
    }

    public Order find(String id) {
        Order order = orders.get(id);
        if (order == null) {
            throw new NoSuchElementException("order " + id + " not found");
        }
        return order;
    }

    public Order ship(String id) {
        Order shipped = find(id).shipped();
        if (orders.replace(id, shipped).status() == Order.Status.PLACED) {
            pending.decrementAndGet();
        }
        log.atInfo().addKeyValue("orderId", id).log("order shipped");
        return shipped;
    }
}
