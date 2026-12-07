package com.jdk.obs;

import static com.jdk.obs.ObservabilityTestSupport.placeOrder;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;

/**
 * Custom and automatic metrics as Prometheus scrapes them. @AutoConfigureMetrics is needed because
 * Spring Boot tests replace real registries (Prometheus, OTLP...) with an in-memory one by default.
 */
@AutoConfigureMetrics
@DirtiesContext                // close the context after the class so the next one re-initialises logging
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class MetricsTest {

    @Value("${local.server.port}")
    int port;

    RestClient http;

    @BeforeEach
    void client() {
        http = ObservabilityTestSupport.client(port);
    }

    double counterValue(String query) {
        Map<String, Object> metric = http.get().uri("/actuator/metrics/" + query).retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() { });
        if (metric == null || !metric.containsKey("measurements")) {
            return 0;                                                    // meter not created yet
        }
        List<Map<String, Object>> measurements = (List<Map<String, Object>>) metric.get("measurements");
        return ((Number) measurements.getFirst().get("value")).doubleValue();
    }

    @Test
    void customCounterCountsOrdersPerChannel() {
        double before = counterValue("orders.placed?tag=channel:mobile");

        placeOrder(http, "mobile", "PEN", 1);
        placeOrder(http, "mobile", "MUG", 2);

        assertThat(counterValue("orders.placed?tag=channel:mobile")).isEqualTo(before + 2);
    }

    @Test
    void prometheusEndpointExposesCustomAndHttpMetrics() {
        String id = (String) placeOrder(http, "web", "PEN", 4).getBody().get("id");
        http.get().uri("/orders/" + id).retrieve().toBodilessEntity();
        placeOrder(http, "web", "PEN", 0);                              // rejected: quantity must be positive

        String scrape = http.get().uri("/actuator/prometheus").retrieve().body(String.class);

        assertThat(scrape)
                // counter: Prometheus adds _total; common tag "application" on every meter
                .containsPattern("orders_placed_total\\{application=\"observability-demo\",channel=\"web\"} \\d")
                // gauge and distribution summary
                .contains("orders_pending{")
                .contains("orders_amount_EUR_sum{")
                // the observation became a timer, tagged with its low-cardinality key-value and the error
                .containsPattern("orders_place_seconds_count\\{[^}]*channel=\"web\"[^}]*error=\"none\"")
                .containsPattern("orders_place_seconds_count\\{[^}]*error=\"IllegalArgumentException\"")
                .contains("orders_rejected_total{")
                // automatic HTTP metric uses the URI TEMPLATE, not /orders/<uuid>: bounded cardinality
                .containsPattern("http_server_requests_seconds_count\\{[^}]*uri=\"/orders/\\{id}\"")
                .contains("http_server_requests_seconds_bucket{")       // histogram enabled -> percentiles in PromQL
                .doesNotContain(id)
                .doesNotContain("sku=");                                // high-cardinality value stayed off metrics
    }

    @Test
    void unknownChannelValuesAreNormalisedToKeepCardinalityBounded() {
        placeOrder(http, "campaign-2026-12-08-abc123", "PEN", 1);

        String scrape = http.get().uri("/actuator/prometheus").retrieve().body(String.class);

        assertThat(scrape).contains("channel=\"other\"").doesNotContain("campaign-2026");
    }
}
