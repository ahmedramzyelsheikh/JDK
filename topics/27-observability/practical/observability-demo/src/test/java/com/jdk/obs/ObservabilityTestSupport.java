package com.jdk.obs;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/** A real HTTP client that never throws on 4xx/5xx, so tests can assert status codes like 503. */
final class ObservabilityTestSupport {

    private ObservabilityTestSupport() {
    }

    static RestClient client(int port) {
        return RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> true, (request, response) -> { })
                .build();
    }

    @SuppressWarnings("unchecked")
    static ResponseEntity<Map<String, Object>> placeOrder(RestClient http, String channel, String sku, int quantity) {
        return (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) http.post().uri("/orders")
                .header("X-Channel", channel)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("sku", sku, "quantity", quantity, "unitPrice", new BigDecimal("2.50")))
                .retrieve()
                .toEntity(Map.class);
    }
}
