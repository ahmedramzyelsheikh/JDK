package com.jdk.micro.resilience;

import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for a remote service called over HTTP. Scripted behaviour per call:
 * 'ok', 'fail' (network error) or 'slow' (takes 500 ms) - so tests are deterministic.
 */
public class FlakyInventoryClient {

    private final Deque<String> script = new ArrayDeque<>();
    private final AtomicInteger calls = new AtomicInteger();
    private String defaultBehaviour = "ok";

    public FlakyInventoryClient behave(String... behaviours) {
        script.clear();
        script.addAll(java.util.List.of(behaviours));
        return this;
    }

    public FlakyInventoryClient thenAlways(String behaviour) {
        this.defaultBehaviour = behaviour;
        return this;
    }

    public int stockOf(String sku) {
        calls.incrementAndGet();
        String behaviour = script.isEmpty() ? defaultBehaviour : script.poll();
        switch (behaviour) {
            case "fail" -> throw new UncheckedIOException(new java.io.IOException("connection reset by inventory-service"));
            case "slow" -> sleep(500);
            case "bad-request" -> throw new IllegalArgumentException("unknown sku " + sku);
            default -> { }
        }
        return 42;
    }

    public int calls() {
        return calls.get();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
