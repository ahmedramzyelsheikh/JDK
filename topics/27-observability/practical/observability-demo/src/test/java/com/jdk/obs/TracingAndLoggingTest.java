package com.jdk.obs;

import static com.jdk.obs.ObservabilityTestSupport.placeOrder;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Distributed tracing and structured logs. @AutoConfigureTracing turns tracing on (tests disable it by default);
 * console logs are switched to JSON (Elastic Common Schema) for this test.
 */
@AutoConfigureTracing
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext                // close the context after the class so the next one re-initialises logging
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "logging.structured.format.console=ecs")
class TracingAndLoggingTest {

    /** W3C Trace Context header: version-traceId(32 hex)-parentSpanId(16 hex)-flags(01 = sampled). */
    static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    @Value("${local.server.port}")
    int port;

    RestClient http;

    @BeforeEach
    void client() {
        http = ObservabilityTestSupport.client(port);
    }

    @Test
    void everyRequestGetsATraceIdThatIsReturnedToTheCaller() {
        ResponseEntity<Map<String, Object>> response = placeOrder(http, "web", "PEN", 1);

        assertThat(response.getHeaders().getFirst("X-Trace-Id")).matches("[0-9a-f]{32}");
    }

    @Test
    void anIncomingTraceparentHeaderContinuesTheCallersTrace() {
        ResponseEntity<String> response = http.post().uri("/orders")
                .header("traceparent", TRACEPARENT)                    // sent by the upstream service / gateway
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("sku", "MUG", "quantity", 1, "unitPrice", new BigDecimal("8.00")))
                .retrieve()
                .toEntity(String.class);

        assertThat(response.getHeaders().getFirst("X-Trace-Id")).isEqualTo(TRACE_ID);   // same trace across services
    }

    @Test
    void logLinesAreJsonWithTheTraceIdAndKeyValues(CapturedOutput output) {
        http.post().uri("/orders")
                .header("traceparent", TRACEPARENT)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("sku", "PEN", "quantity", 3, "unitPrice", new BigDecimal("1.00")))
                .retrieve()
                .toBodilessEntity();

        String line = output.getOut().lines()
                .filter(l -> l.contains("\"order placed\""))
                .reduce((first, second) -> second)                   // the latest one
                .orElseThrow();

        // one JSON object per line: log platforms (Loki, Elasticsearch, Datadog) index every field
        JsonNode json = JsonMapper.shared().readTree(line);

        assertThat(json.at("/log/level").asString()).isEqualTo("INFO");
        assertThat(json.at("/service/name").asString()).isEqualTo("observability-demo");
        assertThat(json.get("message").asString()).isEqualTo("order placed");
        assertThat(json.get("traceId").asString()).isEqualTo(TRACE_ID);   // log <-> trace correlation (from the MDC)
        assertThat(json.get("spanId").asString()).matches("[0-9a-f]{16}");
        assertThat(json.get("orderId").asString()).isNotBlank();          // from addKeyValue(...)
        assertThat(json.get("channel").asString()).isEqualTo("web");
    }
}
