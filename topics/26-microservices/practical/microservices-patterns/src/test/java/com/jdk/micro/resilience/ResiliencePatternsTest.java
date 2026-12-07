package com.jdk.micro.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Each resilience pattern of the README, demonstrated against a scripted flaky remote service. */
class ResiliencePatternsTest {

    final FlakyInventoryClient inventory = new FlakyInventoryClient();

    @Test
    void retryWithExponentialBackoffRecoversFromTransientFailures() {
        Retry retry = Retry.of("inventory", RetryConfig.custom()
                .maxAttempts(3)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(Duration.ofMillis(20), 2.0))   // 20 ms, 40 ms
                .retryExceptions(UncheckedIOException.class)            // only transient/network errors
                .ignoreExceptions(IllegalArgumentException.class)       // a 4xx won't succeed by retrying
                .build());
        inventory.behave("fail", "fail", "ok");

        int stock = Retry.decorateSupplier(retry, () -> inventory.stockOf("PEN")).get();

        assertThat(stock).isEqualTo(42);
        assertThat(inventory.calls()).isEqualTo(3);
    }

    @Test
    void retryDoesNotRetryNonTransientErrors() {
        Retry retry = Retry.of("inventory", RetryConfig.custom().maxAttempts(3)
                .retryExceptions(UncheckedIOException.class).ignoreExceptions(IllegalArgumentException.class).build());
        inventory.behave("bad-request");

        assertThatThrownBy(() -> Retry.decorateSupplier(retry, () -> inventory.stockOf("???")).get())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(inventory.calls()).isEqualTo(1);
    }

    @Test
    void circuitBreakerOpensFailsFastThenRecoversThroughHalfOpen() throws InterruptedException {
        CircuitBreaker breaker = CircuitBreaker.of("inventory", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)                                // >= 50% failures -> OPEN
                .waitDurationInOpenState(Duration.ofMillis(200))         // then allow trial calls
                .permittedNumberOfCallsInHalfOpenState(2)
                .build());
        Supplier<Integer> guarded = CircuitBreaker.decorateSupplier(breaker, () -> inventory.stockOf("PEN"));
        inventory.behave("ok", "fail", "fail", "fail").thenAlways("ok");
        List<State> states = new ArrayList<>();

        for (int i = 0; i < 4; i++) {
            try {
                guarded.get();
            } catch (UncheckedIOException ignored) {
                // failures are recorded by the breaker
            }
        }
        states.add(breaker.getState());                                  // OPEN (75% failures)

        int callsBefore = inventory.calls();
        assertThatThrownBy(guarded::get).isInstanceOf(CallNotPermittedException.class);   // fail fast...
        assertThat(inventory.calls()).isEqualTo(callsBefore);                               // ...without calling the service

        Thread.sleep(250);                                               // wait duration elapses
        guarded.get();                                                   // first trial call moves OPEN -> HALF_OPEN
        states.add(breaker.getState());
        guarded.get();                                                   // second successful trial -> CLOSED
        states.add(breaker.getState());

        assertThat(states).containsExactly(State.OPEN, State.HALF_OPEN, State.CLOSED);
    }

    @Test
    void fallbackGivesADegradedAnswerWhenTheCallIsNotPermitted() {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("inventory");
        breaker.transitionToOpenState();                                 // pretend the service is known to be down

        int stock;
        try {
            stock = breaker.executeSupplier(() -> inventory.stockOf("PEN"));
        } catch (CallNotPermittedException open) {
            stock = -1;                                                  // fallback: "stock unknown", show "check later"
        }

        assertThat(stock).isEqualTo(-1);
        assertThat(inventory.calls()).isZero();
    }

    @Test
    void timeLimiterStopsWaitingForSlowCalls() {
        TimeLimiter limiter = TimeLimiter.of(Duration.ofMillis(100));
        inventory.behave("slow");

        assertThatThrownBy(() -> limiter.executeFutureSupplier(
                () -> CompletableFuture.supplyAsync(() -> inventory.stockOf("PEN"))))
                .isInstanceOf(TimeoutException.class);
    }

    @Test
    void bulkheadLimitsConcurrentCallsSoOneSlowDependencyCannotTakeAllThreads() throws Exception {
        Bulkhead bulkhead = Bulkhead.of("inventory", BulkheadConfig.custom()
                .maxConcurrentCalls(2)
                .maxWaitDuration(Duration.ZERO)
                .build());
        inventory.thenAlways("slow");
        CountDownLatch started = new CountDownLatch(2);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> bulkhead.executeSupplier(() -> {
                    started.countDown();
                    return inventory.stockOf("PEN");                    // occupies a slot for 500 ms
                }));
            }
            started.await();

            assertThatThrownBy(() -> bulkhead.executeSupplier(() -> inventory.stockOf("PEN")))
                    .isInstanceOf(BulkheadFullException.class);          // third concurrent call rejected immediately
        }
    }

    @Test
    void rateLimiterAllowsOnlySoManyCallsPerPeriod() {
        RateLimiter limiter = RateLimiter.of("partner-api", RateLimiterConfig.custom()
                .limitForPeriod(5)
                .limitRefreshPeriod(Duration.ofSeconds(10))
                .timeoutDuration(Duration.ZERO)
                .build());

        long allowed = java.util.stream.IntStream.range(0, 8).filter(i -> limiter.acquirePermission()).count();

        assertThat(allowed).isEqualTo(5);
    }
}
