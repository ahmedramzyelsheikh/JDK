package com.jdk.micro.saga;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * ORCHESTRATED SAGA: a distributed "transaction" across services without a distributed lock or 2PC.
 * Each step has a compensating action; if a step fails, the completed steps are compensated in REVERSE order.
 * In a real system each step is a call/message to another service and the saga state is persisted.
 */
public class OrderSaga {

    public interface Step {
        String name();

        void execute(String orderId);

        void compensate(String orderId);
    }

    public record Result(boolean completed, List<String> log) { }

    private final List<Step> steps;

    public OrderSaga(List<Step> steps) {
        this.steps = List.copyOf(steps);
    }

    public Result run(String orderId) {
        List<String> log = new ArrayList<>();
        Deque<Step> done = new ArrayDeque<>();
        for (Step step : steps) {
            try {
                step.execute(orderId);
                done.push(step);
                log.add("✔ " + step.name());
            } catch (RuntimeException failure) {
                log.add("✖ " + step.name() + ": " + failure.getMessage());
                while (!done.isEmpty()) {                       // undo in reverse order
                    Step previous = done.pop();
                    previous.compensate(orderId);
                    log.add("↩ compensate " + previous.name());
                }
                return new Result(false, log);
            }
        }
        return new Result(true, log);
    }
}
