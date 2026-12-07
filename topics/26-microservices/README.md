# 26 · Microservices

> When (and when **not**) to split a system into services, how to draw the boundaries, how services talk
> (REST, gRPC, messaging), the infrastructure they need (**API gateway**, service discovery, central
> configuration), the **resilience patterns** that stop one slow service from taking down the rest
> (timeouts, retries with backoff, circuit breaker, bulkhead, rate limiter, fallback), and data across
> services: database per service, **sagas** with compensation, the outbox, CQRS. Practical: every
> Resilience4j pattern tested against a scripted flaky service, plus an orchestrated saga.

---

## 1. Monolith, modular monolith, microservices

```mermaid
flowchart LR
    subgraph M[Monolith]
        direction TB
        UI1[Web layer] --> S1[Orders · Payments · Shipping<br/>mixed together]
        S1 --> DB1[(One database)]
    end
    subgraph MM[Modular monolith]
        direction TB
        UI2[Web layer] --> O2[orders module]
        UI2 --> P2[payments module]
        O2 -->|public API only| P2
        O2 --> DB2[(One database,<br/>schema per module)]
        P2 --> DB2
    end
    subgraph MS[Microservices]
        direction TB
        GW[API gateway] --> O3[Order service]
        GW --> P3[Payment service]
        O3 -->|HTTP / events| P3
        O3 --> DB3[(orders DB)]
        P3 --> DB4[(payments DB)]
    end
```

A **microservice** is a small, independently **deployable** service that owns one business capability and its own data,
and talks to others only over the network through a published API.

| | Monolith | Modular monolith | Microservices |
|---|---|---|---|
| Deploy | one unit | one unit | each service on its own |
| Scaling | whole app | whole app | per service |
| Team autonomy | low (one codebase, one release train) | medium (module owners) | high (team owns service end to end) |
| Calls between parts | method call (ns, can't fail) | method call | network call (ms, **can fail**) |
| Transactions | one ACID transaction | one ACID transaction | **no** cross-service transaction → sagas, eventual consistency |
| Operations | simple | simple | hard: discovery, tracing, many pipelines, many databases |
| Refactoring boundaries | easy | easy | expensive (API contracts, data migration) |

**Start with a (modular) monolith.** Split out a service when you have a concrete reason: a part that must scale or
deploy independently, a separate team, a different technology or availability requirement. Microservices solve an
**organisational** problem (many teams stepping on each other) at a high **technical** cost. Spring Modulith helps
enforce module boundaries inside a monolith and makes a later split cheap.

> The "fallacies of distributed computing" all apply: the network is not reliable, latency is not zero, bandwidth is
> not infinite, the network is not secure, topology changes, there is more than one administrator, transport cost is
> not zero, the network is not homogeneous.

## 2. Drawing the boundaries

* Split by **business capability / bounded context** (Domain-Driven Design), not by technical layer. "Orders",
  "Payments", "Catalog" are good services; "DAO service" or "validation service" are not.
* Each service owns its data. Another service never reads its tables: it calls the API or consumes its events.
* A good boundary has **high cohesion inside, low coupling outside**: most changes touch one service.
* Warning signs of a **distributed monolith**: services that must be deployed together, a shared database, long
  synchronous call chains (A → B → C → D), shared domain libraries that force lock-step upgrades.
* **Conway's law**: systems mirror the communication structure of the organisation. Design teams and services together.
* Migrating a monolith: the **strangler fig** pattern. Put a gateway in front, route one feature at a time to a new
  service, and delete the old code once nothing calls it.

## 3. Communication

```mermaid
flowchart LR
    C[Client] -->|HTTPS / JSON| GW[API gateway]
    GW -->|REST| O[Order service]
    O -->|gRPC: getPrice| P[Pricing service]
    O -->|publish OrderPlaced| K[(Kafka / RabbitMQ)]
    K --> N[Notification service]
    K --> S[Shipping service]
```

| Style | Use | Java / Spring |
|-------|-----|---------------|
| REST over HTTP (topic 08) | public and most internal APIs, queries that need an answer now | `RestClient`, HTTP interface clients (`@HttpExchange`), `WebClient` |
| gRPC (Protocol Buffers over HTTP/2) | fast internal calls, streaming, strict contracts | `grpc-java`, Spring gRPC |
| Messaging / events (topic 25) | notifications, integration, long-running work, decoupling | `KafkaTemplate`, `@KafkaListener`, `RabbitTemplate` |
| GraphQL | many clients needing different shapes of data | Spring for GraphQL |

**Declarative HTTP clients**: define an interface, and Spring generates the client (Spring Framework 6+, grouped
registration with `@ImportHttpServices` in Framework 7 / Boot 4). This replaces OpenFeign in new code.

```java
@HttpExchange("/inventory")
public interface InventoryClient {
    @GetExchange("/{sku}/stock")
    int stockOf(@PathVariable String sku);
}
```

Rules for synchronous calls:

* **Always set connect and read timeouts.** The default is often "wait forever", so one hung service eats all threads.
* Keep call chains short; prefer events for "tell others something happened".
* Version APIs and stay backward compatible (add fields, never rename or remove) so services deploy independently.
* Propagate a **correlation / trace id** on every call (topic 27).

## 4. Infrastructure every microservice system needs

```mermaid
flowchart TB
    Client --> GW[API gateway<br/>routing · auth · rate limit · CORS]
    GW --> REG{{Service registry<br/>Eureka / Consul / Kubernetes DNS}}
    GW --> O1[order-service #1]
    GW --> O2[order-service #2]
    O1 --> REG
    O2 --> REG
    CFG[Config server<br/>Git-backed / ConfigMaps] -.config at startup.-> O1
    CFG -.-> O2
    O1 -.traces · metrics · logs.-> OBS[Observability<br/>topic 27]
```

| Concern | What it does | Options |
|---------|--------------|---------|
| **API gateway** | single entry point: routing, TLS, authentication (validate the JWT once, topic 21), rate limiting, CORS, request aggregation | Spring Cloud Gateway, Kong, NGINX, cloud API gateways |
| **Backend for frontend (BFF)** | a gateway per client type (web, mobile) shaping data for it | Spring Cloud Gateway, a small Spring Boot app |
| **Service discovery** | find the current addresses of a service's instances | Kubernetes Services/DNS (the usual choice today), Eureka, Consul |
| Client-side load balancing | spread calls over instances | Spring Cloud LoadBalancer, Kubernetes does it for you |
| **Central configuration** | config outside the artifact, per environment, refreshable | Spring Cloud Config, Kubernetes ConfigMaps/Secrets, Vault |
| Service mesh | mTLS, retries, timeouts, traffic shifting in a sidecar proxy instead of in code | Istio, Linkerd |
| Observability | trace a request across services | Micrometer Tracing + OpenTelemetry (topic 27) |

```yaml
# Spring Cloud Gateway (application.yml)
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: orders
              uri: lb://order-service          # lb:// = resolve through discovery + load balance
              predicates:
                - Path=/api/orders/**
              filters:
                - StripPrefix=1
                - name: CircuitBreaker
                  args: { name: orders, fallbackUri: forward:/fallback/orders }
```

## 5. Resilience patterns

In a monolith a slow method makes one request slow. In microservices a slow dependency makes callers wait, their
threads fill up, *their* callers wait, and the whole system fails together: a **cascading failure**. The patterns
below contain the damage. Resilience4j is the standard Java library; the practical tests each one.

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN: failure rate ≥ threshold<br/>(over the sliding window)
    OPEN --> HALF_OPEN: wait duration elapsed
    HALF_OPEN --> CLOSED: trial calls succeed
    HALF_OPEN --> OPEN: trial calls fail
    note right of OPEN: calls fail immediately<br/>(CallNotPermittedException)<br/>without touching the service
```

| Pattern | Problem it solves | Key settings | Resilience4j |
|---------|-------------------|--------------|--------------|
| **Timeout** | waiting forever for a hung service | connect/read timeout; total time budget | HTTP client config, `TimeLimiter` |
| **Retry** | transient failures (network blip, restart, 503) | max attempts, **exponential backoff + jitter**, which exceptions | `Retry` |
| **Circuit breaker** | hammering a service that is down; slow failures | failure-rate / slow-call threshold, window size, wait in open state | `CircuitBreaker` |
| **Fallback** | the user needs *some* answer | cached value, default, "try later", degraded feature | `fallbackMethod`, try/catch |
| **Bulkhead** | one slow dependency using all threads | max concurrent calls per dependency | `Bulkhead`, `ThreadPoolBulkhead` |
| **Rate limiter** | protecting yourself or a partner from too many calls | permits per period | `RateLimiter` |

Retry rules:

* Retry only **transient** errors (I/O errors, timeouts, 502/503/504, 429 with `Retry-After`). Never retry 400/401/404:
  the same request fails the same way.
* Only retry **idempotent** operations, or make them idempotent with an **idempotency key** (`Idempotency-Key` header,
  the server stores processed keys). Retrying a non-idempotent `POST /payments` can charge a customer twice.
* Use exponential backoff **with jitter** so thousands of clients don't retry in sync (a "retry storm").
* Retries multiply: 3 retries at each of 3 layers = up to 27 calls. Retry at one layer, usually the outermost caller.

Order when combining (the Resilience4j Spring Boot default, outermost first):
`Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ( call ) ) ) ) )`. With Retry outside the breaker,
`CallNotPermittedException` should be excluded from retries.

```java
// Spring Boot: the resilience4j Spring Boot module + AspectJ starter; configure in application.yml
@CircuitBreaker(name = "inventory", fallbackMethod = "stockUnknown")
@Retry(name = "inventory")
public int stockOf(String sku) {
    return inventoryClient.stockOf(sku);
}

private int stockUnknown(String sku, Throwable cause) {   // same parameters + the exception
    return -1;                                            // UI shows "availability unknown"
}
```

```yaml
resilience4j:
  circuitbreaker:
    instances:
      inventory:
        sliding-window-size: 20
        failure-rate-threshold: 50
        slow-call-duration-threshold: 2s
        wait-duration-in-open-state: 30s
  retry:
    instances:
      inventory:
        max-attempts: 3
        wait-duration: 200ms
        enable-exponential-backoff: true
        retry-exceptions: [java.io.IOException]
```

Spring Framework 7 also ships simple built-in `@Retryable` and `@ConcurrencyLimit` annotations (enable with
`@EnableResilientMethods`). Use them for basic retries; use Resilience4j when you need circuit breakers, rate limiters
and metrics. All annotation-based variants are **proxy-based**: self-invocation skips them (topic 06.09).

## 6. Data across services

**Database per service.** Each service owns its schema; no other service connects to it. This keeps services
independently deployable, but you lose joins and ACID transactions across services.

| Need | Monolith answer | Microservices answer |
|------|-----------------|----------------------|
| Update data in two services atomically | one transaction | **saga** (local transactions + compensations) |
| Save state and publish an event | – | **transactional outbox** (topic 25) |
| Query data owned by several services | SQL join | API composition (gateway/BFF calls several services), or **CQRS** read model built from events |
| Keep a copy of another service's data | – | subscribe to its events, store only the fields you need |

Two-phase commit (XA) across services is avoided: it blocks on the slowest participant, needs every participant up,
and most brokers and NoSQL stores don't support it.

### Sagas

A saga is a sequence of local transactions. Each step has a **compensating action** that semantically undoes it
(refund, not "delete the payment row"). If a step fails, the completed steps are compensated **in reverse order**.

```mermaid
sequenceDiagram
    participant O as Order saga (orchestrator)
    participant I as Inventory
    participant P as Payment
    participant S as Shipping
    O->>I: reserve stock
    I-->>O: reserved ✔
    O->>P: charge card
    P-->>O: charged ✔
    O->>S: create shipment
    S-->>O: courier unavailable ✖
    O->>P: refund (compensate)
    O->>I: release stock (compensate)
    Note over O: order → CANCELLED
```

| | Orchestration | Choreography |
|---|---|---|
| How | a central orchestrator tells each service what to do | each service reacts to events and emits its own |
| Flow visible in | one place (the orchestrator) | spread over services |
| Coupling | services depend on the orchestrator's commands | services depend on each other's events |
| Good for | complex flows, many steps, clear ownership | short flows, few services |
| Tools | plain code + persisted state, Temporal, Camunda, Axon | Kafka/RabbitMQ events |

Saga corner cases:

* There is no isolation: other requests can see intermediate state ("stock reserved, payment pending"). Model it
  explicitly with states such as `PENDING`, and use semantic locks if needed.
* Compensations must be **idempotent and retryable**: they can be delivered twice and must not fail for good.
* Some steps cannot be undone (an email was sent). Put them **last** (pivot / retryable steps) or compensate with a
  follow-up ("sorry, your order was cancelled").
* Persist saga state, so a crashed orchestrator resumes instead of leaving half-done orders.

### CQRS and event sourcing (short)

* **CQRS**: separate the write model (commands, normalised, validated) from one or more read models (denormalised,
  built from events, fast to query). Useful for cross-service queries and very different read/write loads.
* **Event sourcing**: store the sequence of events as the source of truth and derive the current state by replaying
  them. Full audit trail and time travel, but harder to evolve schemas and query. Use it only where the history *is* the
  domain (ledgers, bookings).

## 7. Testing microservices

| Level | What | Tools |
|-------|------|-------|
| Unit | domain logic, sagas, mappers | JUnit, AssertJ, Mockito (topic 13) |
| Integration | one service with its real DB/broker | `@SpringBootTest` + Testcontainers (topic 23) |
| **Contract** | provider and consumer agree on the API, without deploying both | Spring Cloud Contract, Pact |
| Component | one service with its dependencies stubbed over HTTP | WireMock, MockServer |
| End-to-end | the whole system | few, slow, flaky: keep a handful of critical journeys |
| Resilience | behaviour under failures | scripted fakes (the practical), Toxiproxy, chaos engineering |

## 8. Deployment

* One container image per service (topic 24), built and deployed by its own pipeline (topic 28).
* Kubernetes is the usual runtime: Deployments, Services (discovery + load balancing), ConfigMaps/Secrets,
  **liveness and readiness probes** (Spring Boot Actuator `/actuator/health/liveness` and `/readiness`), horizontal
  autoscaling.
* **Graceful shutdown** (`server.shutdown=graceful`) so in-flight requests finish during rolling updates.
* Release safely: rolling, blue-green and canary deployments, feature flags.
* Make services **stateless** (sessions in Redis or JWTs) so any instance can serve any request.

---

## 9. Corner cases and pitfalls

* **No timeout** on an HTTP client is the most common cause of cascading failures.
* A circuit breaker per *dependency*, not one global breaker, otherwise one bad service blocks calls to healthy ones.
* Circuit breakers count failures **per instance** of your service: 10 instances each need their own failures before
  opening.
* Fallbacks that call another remote service can fail too. Prefer local data (a cache, a default).
* Treat `CallNotPermittedException` (breaker open) and `BulkheadFullException` as "service unavailable" (503 with
  `Retry-After`), not as 500.
* Retrying inside a database transaction holds locks and connections for the whole backoff time.
* Clock skew between machines: don't order events across services by wall-clock timestamps.
* Shared "common" libraries with domain classes couple services. Share only technical utilities, and version them.
* Too many tiny services ("nanoservices"): every call is now a network call, every feature a multi-repo change.

## 10. Packages / libraries and why

| Dependency | Why |
|------------|-----|
| `io.github.resilience4j:resilience4j-*` (used in the practical) | circuit breaker, retry, time limiter, bulkhead, rate limiter as plain Java decorators |
| `io.github.resilience4j` Spring Boot module (`resilience4j-spring-boot3` or the one matching your Boot generation) + `spring-boot-starter-aspectj` (`-aop` before Boot 4) | annotations (`@CircuitBreaker`, `@Retry`...), YAML config, Actuator metrics and health |
| `spring-cloud-starter-circuitbreaker-resilience4j` | Spring Cloud's breaker abstraction (`CircuitBreakerFactory`), used by Gateway |
| `spring-cloud-starter-gateway-server-webflux` | API gateway: routes, filters, rate limiting, breaker fallback |
| `spring-cloud-starter-netflix-eureka-client` / `-server` | service registry when you're not on Kubernetes |
| `spring-cloud-starter-config` / `spring-cloud-config-server` | centralised, Git-backed configuration |
| `spring-cloud-starter-loadbalancer` | client-side load balancing for `lb://` URIs and `@LoadBalanced` clients |
| `spring-web` `RestClient` + `@HttpExchange` | declarative HTTP clients (instead of OpenFeign, now in maintenance mode) |
| `spring-cloud-contract` / Pact | consumer-driven contract tests |
| `spring-modulith` | enforce module boundaries in a modular monolith, events between modules |
| Temporal / Camunda | durable workflow engines for long-running sagas |

Spring Cloud versions follow a release train compatible with a Spring Boot generation: import the
`spring-cloud-dependencies` BOM that matches your Boot version.

---

## 11. Practical

`practical/microservices-patterns` uses plain Resilience4j decorators (no Spring) so every setting is visible.
`FlakyInventoryClient` plays a remote service with a scripted answer per call (`ok`, `fail`, `slow`, `bad-request`),
so the tests are deterministic.

| Test | Shows |
|------|-------|
| `ResiliencePatternsTest.retryWithExponentialBackoff…` | 2 network failures then success: 3 calls, backoff 20 ms → 40 ms |
| `…retryDoesNotRetryNonTransientErrors` | an `IllegalArgumentException` (a "400") is called once, not retried |
| `…circuitBreakerOpensFailsFastThenRecoversThroughHalfOpen` | 3 of 4 calls fail → **OPEN**; next call fails fast **without** calling the service; after the wait → **HALF_OPEN** → **CLOSED** |
| `…fallbackGivesADegradedAnswer…` | breaker open → fallback value, zero remote calls |
| `…timeLimiterStopsWaitingForSlowCalls` | a 500 ms call is abandoned after 100 ms (`TimeoutException`) |
| `…bulkheadLimitsConcurrentCalls…` | 2 slots busy with slow calls → the 3rd call is rejected immediately (`BulkheadFullException`) |
| `…rateLimiterAllowsOnlySoManyCallsPerPeriod` | 5 permits per period → exactly 5 of 8 calls allowed |
| `OrderSagaTest` | orchestrated saga: happy path; payment declined → stock released; shipping down → refund **then** release (reverse order) |

```bash
./mvnw -f topics/pom.xml -pl 26-microservices/practical/microservices-patterns verify
```

No Docker needed.

## 12. Interview questions

1. Monolith vs microservices: what do you gain and what do you pay? When would you *not* use microservices?
2. How do you decide service boundaries? What is a distributed monolith?
3. What does an API gateway do? What is a BFF?
4. How does service discovery work, and how does Kubernetes do it?
5. Explain the circuit breaker states. Why fail fast instead of waiting?
6. Which errors should you retry, and what can go wrong with retries? What is jitter for?
7. What is a bulkhead? How is it different from a rate limiter?
8. Why "database per service"? How do you query data owned by several services?
9. What is a saga? Orchestration vs choreography? What makes a good compensating action?
10. Why not two-phase commit? How does the outbox help a saga?
11. How do you test that two services agree on an API without deploying both?

## Exercises

- [ ] Add a `slowCallRateThreshold` test: the breaker should open when calls are *slow*, even if none fail.
- [ ] Combine Retry + CircuitBreaker + fallback on one supplier (`Decorators.ofSupplier(...)` from
      `resilience4j-all`) and check that an open breaker is **not** retried.
- [ ] Persist the saga's progress (step index + status) in a map that survives a simulated crash, and resume it.
- [ ] Rewrite the order saga as **choreography**: each "service" listens to an event and publishes the next one, and a
      failure event triggers the compensations.
- [ ] Split the topic 23 inventory service in two Spring Boot apps (orders, inventory) behind Spring Cloud Gateway,
      calling each other through an `@HttpExchange` client guarded by `@CircuitBreaker`.
