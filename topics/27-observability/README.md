# 27 · Observability

> Knowing what your service is doing in production without attaching a debugger. The three signals,
> **logs, metrics and traces**, and how they connect; **Spring Boot Actuator** (health, liveness vs
> readiness, info, loggers); **Micrometer** metrics (counters, gauges, timers, distribution summaries,
> tags and cardinality, percentiles) exported to **Prometheus**; the Observation API; distributed
> **tracing** with Micrometer Tracing + **OpenTelemetry** and W3C trace context; **structured JSON
> logs** correlated with traces; dashboards, alerts, SLOs. Practical: 9 tests over real HTTP.

---

## 1. Monitoring vs observability

**Monitoring** answers questions you knew to ask in advance ("is CPU above 90%?"). **Observability** is being able to
answer *new* questions about a running system from the data it emits ("why are checkout requests from the mobile app
slow since 14:05?"), without shipping new code.

```mermaid
flowchart LR
    APP[Spring Boot service] -->|logs: what happened| L[(Loki / Elasticsearch)]
    APP -->|metrics: how much, how fast| M[(Prometheus / Mimir)]
    APP -->|traces: where the time went| T[(Tempo / Jaeger / Zipkin)]
    L --> G[Grafana<br/>dashboards · alerts · explore]
    M --> G
    T --> G
    M -.exemplar: traceId.-> T
    L -.traceId field.-> T
```

| Signal | Answers | Shape | Cost | Example |
|--------|---------|-------|------|---------|
| **Logs** | *what* happened, with details | discrete events (text / JSON) | high volume, expensive to keep | `order placed orderId=… amount=7.50` |
| **Metrics** | *how much / how fast*, trends, alerting | numbers aggregated over time, with tags | cheap, fixed size | `http_server_requests_seconds_count{uri="/orders",status="500"}` |
| **Traces** | *where* the time went across services | tree of timed spans per request | sampled | gateway 120 ms → orders 95 ms → payments 80 ms |

They become powerful when **correlated**: the same `traceId` appears in the log lines, on the spans and as an
exemplar on a latency metric, so you jump from a spike on a dashboard to a slow trace to its log lines.

## 2. Spring Boot Actuator

`spring-boot-starter-actuator` adds production endpoints under `/actuator`.

| Endpoint | Shows |
|----------|-------|
| `health` (+ `/liveness`, `/readiness`) | UP/DOWN of the app and its dependencies (DB, disk, Redis, brokers, custom checks) |
| `info` | build, git, Java, OS and custom `info.*` properties |
| `metrics` | every Micrometer meter, drill down with `?tag=key:value` |
| `prometheus` | all metrics in Prometheus text format (needs `micrometer-registry-prometheus`) |
| `loggers` | read and **change log levels at runtime** (`POST /actuator/loggers/com.jdk {"configuredLevel":"DEBUG"}`) |
| `env`, `configprops`, `beans`, `mappings`, `conditions` | configuration and wiring (sensitive, keep private) |
| `threaddump`, `heapdump` | diagnostics (topic 06.08) |

```properties
management.endpoints.web.exposure.include=health,info,metrics,prometheus,loggers
management.endpoint.health.show-details=always          # when-authorized in production
management.endpoint.health.probes.enabled=true
management.endpoint.health.group.readiness.include=readinessState,paymentGateway
```

Only `health` is exposed over HTTP by default. **Protect actuator endpoints**: expose the minimum, put them on a
separate management port (`management.server.port=8081`) that is not routed publicly, or secure them with Spring
Security (topic 21). `env` and `heapdump` can leak secrets.

### Health: liveness vs readiness

```mermaid
flowchart LR
    K[Kubernetes kubelet] -->|livenessProbe /actuator/health/liveness| A[App]
    K -->|readinessProbe /actuator/health/readiness| A
    A -->|liveness DOWN| R[restart the container]
    A -->|readiness DOWN| S[remove pod from Service<br/>no traffic, no restart]
```

| Probe | Question | Should include |
|-------|----------|----------------|
| **Liveness** | is the process broken beyond repair (deadlock, corrupted state)? | only internal state |
| **Readiness** | can it serve traffic *right now*? | warm-up done, required dependencies reachable |

**Never put external dependencies in liveness**: if the database is down, restarting every pod doesn't fix the database
and causes a restart storm. A custom check is a `HealthIndicator` bean (practical: `PaymentGatewayHealthIndicator`).
DOWN returns HTTP **503**, so load balancers stop routing.

## 3. Metrics with Micrometer

Micrometer is the "SLF4J of metrics": you instrument once against its API, and a registry exports to Prometheus,
OTLP, Datadog, CloudWatch, New Relic and others.

| Meter | Measures | Example | Prometheus name |
|-------|----------|---------|-----------------|
| **Counter** | a count that only goes up | orders placed, errors | `orders_placed_total` |
| **Gauge** | a current value, up and down | queue size, pending orders, pool usage | `orders_pending` |
| **Timer** | count + total time + max (+ histogram) of events | request latency | `…_seconds_count`, `_sum`, `_max`, `_bucket` |
| **DistributionSummary** | distribution of non-time values | order amount, payload size | `orders_amount_EUR_sum` |
| LongTaskTimer | currently running long tasks | batch jobs | `…_active_seconds` |

```java
Counter.builder("orders.placed").tag("channel", channel).register(registry).increment();
registry.gauge("orders.pending", pendingAtomicInteger);     // keep a strong reference to the AtomicInteger
Timer.builder("payments.call").publishPercentileHistogram().register(registry).record(() -> client.charge(…));
```

Automatic metrics you get for free: `http.server.requests` (every endpoint, tagged with method, **URI template**,
status, outcome, exception), `http.client.requests` (`RestClient`/`WebClient` built from Boot's builders), JVM memory,
GC, threads, class loading, CPU, uptime, HikariCP pool, Tomcat sessions, cache hit ratio, Kafka/RabbitMQ clients,
logback events by level.

### Tags and cardinality

Every unique combination of tag values is a separate **time series** stored by the monitoring system.

* Tag values must come from a **small, bounded set**: `status=200|404|500`, `channel=web|mobile|partner`.
* **Never** tag with user ids, order ids, emails, full URLs, raw client input or timestamps: millions of series, a
  huge bill, and a crashed Prometheus. Spring uses `/orders/{id}`, not `/orders/123`, for this reason.
* Normalise unknown values to `other` (the practical does this for the `X-Channel` header).
* Put high-cardinality details on **spans** and **logs** instead.

### Percentiles and histograms

Averages hide problems: a mean of 50 ms can contain 1% of requests taking 5 s. Use **percentiles** (p50, p95, p99).
`management.metrics.distribution.percentiles-histogram.http.server.requests=true` publishes histogram buckets, and
Prometheus computes percentiles across all instances:

```promql
histogram_quantile(0.99, sum by (le, uri) (rate(http_server_requests_seconds_bucket{application="orders"}[5m])))
sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m])) / sum(rate(http_server_requests_seconds_count[5m]))
```

Client-side percentiles (`percentiles=0.95,0.99`) are cheaper but **cannot be aggregated** across instances.

### Push vs pull

| | Pull (Prometheus scrapes `/actuator/prometheus`) | Push (OTLP, Datadog, CloudWatch) |
|---|---|---|
| Who sends | Prometheus fetches every N seconds | the app sends every step |
| Discovers targets | needs service discovery (Kubernetes annotations) | no |
| Short-lived jobs | needs a Pushgateway | fine |

## 4. The Observation API

`Observation` (Micrometer 1.10+, Spring 6+) instruments code **once** and produces several signals through handlers: a
timer metric, a trace span, and log correlation.

```java
Observation.createNotStarted("orders.place", observationRegistry)
        .contextualName("place order")                 // span name
        .lowCardinalityKeyValue("channel", channel)    // metric tag AND span attribute
        .highCardinalityKeyValue("sku", sku)           // span attribute only
        .observe(() -> placeOrder(…));                 // times it, records errors, opens/closes the span
```

The annotation form is `@Observed(name = "orders.place")` (needs AspectJ; proxy-based like `@Transactional`). Spring
MVC, `RestClient`, `WebClient`, JDBC (with datasource-micrometer), Kafka, RabbitMQ and Spring Data are already
instrumented with observations.

## 5. Distributed tracing

A **trace** is the whole journey of one request; it is a tree of **spans** (one timed operation each: an HTTP call, a
DB query, a message publish). Every span carries the `traceId`, its own `spanId` and its parent's id.

```mermaid
sequenceDiagram
    participant GW as API gateway
    participant O as order-service
    participant P as payment-service
    participant DB as orders DB
    Note over GW: new trace 4bf92f…, span A
    GW->>O: POST /orders  traceparent: 00-4bf92f…-A-01
    Note over O: span B (parent A)
    O->>DB: INSERT order (span C, parent B)
    O->>P: POST /payments  traceparent: 00-4bf92f…-B-01
    Note over P: span D (parent B)
    P-->>O: 201
    O-->>GW: 201  X-Trace-Id: 4bf92f…
```

| Concept | Meaning |
|---------|---------|
| **Context propagation** | trace context travels in headers (`traceparent`, W3C Trace Context, the default) or message headers for Kafka/RabbitMQ |
| **Sampling** | which traces are recorded: `management.tracing.sampling.probability=0.1` keeps 10%. Head sampling decides at the start; tail sampling (in the OpenTelemetry Collector) keeps all errors and slow traces |
| **Baggage** | custom key-values propagated with the trace (e.g. tenant id), can be copied to the MDC |
| **Exemplars** | a traceId attached to a metric sample, linking a latency spike to an example trace |

In Spring Boot 4: `spring-boot-starter-opentelemetry` (Micrometer Tracing → OpenTelemetry bridge + OTLP exporter).
Spring's observations create the spans, and `RestClient`/`WebClient`/`KafkaTemplate` built from Boot's auto-configured
builders propagate context automatically. Create clients **from the injected builder**, not with `RestClient.create()`,
or propagation stops at that service.

**OpenTelemetry (OTel)** is the vendor-neutral standard for telemetry: an API, SDKs, the **OTLP** protocol and the
**Collector** (receives, processes, samples and forwards to any backend). Alternatives to in-app instrumentation: the
OpenTelemetry Java **agent** (`-javaagent:opentelemetry-javaagent.jar`) instruments libraries with no code changes.

## 6. Structured, correlated logs

Plain text is for humans; machines need fields. Spring Boot 3.4+ writes **structured JSON logs** with one property:

```properties
logging.structured.format.console=ecs        # ecs (Elastic Common Schema), logstash or gelf
```

```json
{"@timestamp":"…","log":{"level":"INFO","logger":"com.jdk.obs.orders.OrderService"},
 "service":{"name":"observability-demo"},"message":"order placed",
 "traceId":"4bf92f3577b34da6a3ce929d0e0e4736","spanId":"ac66226529458783",
 "orderId":"2e125c55-…","channel":"web","amount":3.00,"ecs":{"version":"8.11"}}
```

* With tracing on, Boot puts `traceId`/`spanId` in the **MDC** (topic 15), so every log line of a request carries
  them. The default text pattern shows `[traceId-spanId]` too (`logging.pattern.correlation`).
* Add fields with the SLF4J 2 fluent API: `log.atInfo().addKeyValue("orderId", id).log("order placed")`, or the MDC
  for values that apply to a whole request.
* Log to **stdout**; the platform (Kubernetes, Docker) collects it. Don't manage log files inside containers.
* Never log secrets, tokens, passwords, full card numbers or unnecessary personal data.
* Use levels on purpose: ERROR = someone must act, WARN = unexpected but handled, INFO = business events, DEBUG = details
  you turn on at runtime via `/actuator/loggers`.

## 7. Dashboards, alerts and SLOs

| Method | For | Signals |
|--------|-----|---------|
| **RED** | request-driven services | **R**ate, **E**rrors, **D**uration |
| **USE** | resources (CPU, pools, queues) | **U**tilisation, **S**aturation, **E**rrors |
| Four golden signals (Google SRE) | any user-facing service | latency, traffic, errors, saturation |

* **SLI** (indicator): a measured ratio, e.g. "share of requests answered successfully in under 300 ms".
* **SLO** (objective): the target, e.g. "99.9% over 30 days". The remaining 0.1% is the **error budget**: while
  there's budget left you ship features; when it's spent you work on reliability.
* **SLA** (agreement): a contract with consequences, looser than the SLO.
* Alert on **symptoms users feel** (error rate, latency SLO burn rate), not on causes (CPU 80%). Every alert must be
  actionable and link to a runbook; noisy alerts get ignored.

---

## 8. Corner cases and pitfalls

* Unbounded tag values (ids, raw URLs, client headers) explode metric cardinality. Normalise them.
* `registry.gauge(name, obj)` holds a **weak** reference: if nothing else references `obj`, the gauge reads `NaN`.
* Spring Boot **tests** replace real metric registries with a simple in-memory one and turn tracing off:
  `@AutoConfigureMetrics` / `@AutoConfigureTracing` (Boot 4 modules `spring-boot-micrometer-*-test`) turn them back on.
* Logback is configured once per JVM while a context is open: a second cached test context with a different
  `logging.*` setting keeps the first configuration (the practical closes contexts with `@DirtiesContext`).
* Thread hops lose the trace context (`@Async`, executors, `CompletableFuture`): use context-propagating executors
  (`ContextExecutorService`, `ContextSnapshot`) or Boot's auto-configured task executors.
* Clients created with `new RestTemplate()` / `RestClient.create()` are not instrumented: no metrics, no propagation.
* Sampling 100% in production is expensive; sampling too little hides rare errors. Use tail sampling for errors.
* Health checks that call slow dependencies on every probe can overload them: cache results or use timeouts.
* Exposing all actuator endpoints publicly leaks configuration, environment variables and heap dumps.

## 9. Packages / libraries and why

| Dependency | Why |
|------------|-----|
| `spring-boot-starter-actuator` | health, info, metrics, loggers endpoints; Micrometer core and observation support |
| `io.micrometer:micrometer-registry-prometheus` | `/actuator/prometheus` for scraping |
| `spring-boot-starter-opentelemetry` (Boot 4) | Micrometer Tracing + OpenTelemetry bridge, OTLP export of traces and metrics |
| `io.micrometer:micrometer-registry-otlp` | push metrics over OTLP (comes with the OpenTelemetry starter) |
| `micrometer-tracing-bridge-brave` + Zipkin reporter | the alternative tracer (Brave/Zipkin) |
| `net.ttddyy.observation:datasource-micrometer-spring-boot` | spans and metrics for every JDBC query |
| `io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0` | ship logs over OTLP |
| `spring-boot-micrometer-metrics-test`, `spring-boot-micrometer-tracing-test` | `@AutoConfigureMetrics`, `@AutoConfigureTracing` in tests |
| Prometheus, Grafana, Loki, Tempo, Jaeger, OpenTelemetry Collector | the usual open-source backend (`grafana/otel-lgtm` bundles them for development) |

---

## 10. Practical

`practical/observability-demo` is a small order API: `POST /orders`, `GET /orders/{id}`, `POST /orders/{id}/ship`.

| Class | Shows |
|-------|-------|
| `OrderService` | counter, gauge, distribution summary, an `Observation` (timer + span), normalised tag values, fluent key-value logging |
| `PaymentGatewayHealthIndicator` | custom health component in the readiness group only |
| `TraceIdResponseFilter` | returns `X-Trace-Id` so callers and support can quote it |
| `application.properties` / `application-otel.properties` | exposure, probes, common tags, histograms, sampling; OTLP export and JSON logs in the `otel` profile |

| Test | Shows |
|------|-------|
| `HealthEndpointTest` | health lists every component; payment gateway down → health and readiness **503**, liveness still **200**; custom info |
| `MetricsTest` | per-channel counter via `/actuator/metrics`; Prometheus scrape contains the counter with common tag, gauge, summary, observation timer with `error` tag, `http_server_requests` with URI **template** and histogram buckets, and **no** order ids or SKUs; unknown channel → `other` |
| `TracingAndLoggingTest` | every response has a 32-hex trace id; an incoming W3C `traceparent` **continues** the caller's trace; log lines are ECS JSON with `traceId`, `spanId` and the key-values |

```bash
./mvnw -f topics/pom.xml -pl 27-observability/practical/observability-demo verify     # no Docker needed

# see it in Grafana (traces in Tempo, metrics in Prometheus):
docker compose -f topics/27-observability/practical/compose.yaml up -d
./mvnw -f topics/pom.xml -pl 27-observability/practical/observability-demo spring-boot:run -Dspring-boot.run.profiles=otel
curl -X POST localhost:8080/orders -H "Content-Type: application/json" -d '{"sku":"PEN","quantity":2,"unitPrice":2.5}'
# open http://localhost:3000 (admin/admin) → Explore → Tempo / Prometheus
```

## 11. Interview questions

1. What are the three pillars of observability, and how do you correlate them?
2. Liveness vs readiness probe: what goes into each, and why not check the database in liveness?
3. Counter vs gauge vs timer: give an example of each.
4. What is metric cardinality and why does tagging with user id break Prometheus?
5. Why are averages misleading for latency? Why can't client-side percentiles be aggregated?
6. How does a trace id get from one service to the next? What is W3C `traceparent`?
7. Head vs tail sampling?
8. Why structured logs? How do you get the trace id into every log line?
9. RED vs USE method? What are SLI, SLO, SLA and an error budget?
10. Which actuator endpoints are dangerous to expose and how do you protect them?

## Exercises

- [ ] Add a `Timer` around a simulated payment call with `publishPercentileHistogram()` and query its p99 in PromQL.
- [ ] Annotate a method with `@Observed` (add the AspectJ starter) and check that the timer and span appear.
- [ ] Call another service with a `RestClient` built from the injected `RestClient.Builder` and verify in Tempo that
      both services share one trace.
- [ ] Add `datasource-micrometer` to the topic 23 inventory service and look at the SQL spans.
- [ ] Move the actuator to `management.server.port=8081` and change the Docker `HEALTHCHECK` of topic 24 accordingly.
- [ ] Write an alert rule: error rate above 5% for 5 minutes on `http_server_requests_seconds_count`.
