package com.jdk.obs;

import static org.assertj.core.api.Assertions.assertThat;

import com.jdk.obs.payment.PaymentGateway;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;

/** Health, liveness vs readiness, and info, over real HTTP. */
@DirtiesContext                // close the context after the class so the next one re-initialises logging
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HealthEndpointTest {

    static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() { };

    @Value("${local.server.port}")
    int port;

    @Autowired
    PaymentGateway paymentGateway;

    RestClient http;

    @BeforeEach
    void client() {
        http = ObservabilityTestSupport.client(port);
    }

    @AfterEach
    void restore() {
        paymentGateway.setReachable(true);
    }

    ResponseEntity<Map<String, Object>> get(String path) {
        return http.get().uri(path).retrieve().toEntity(JSON);
    }

    @Test
    void healthIsUpAndListsEveryComponent() {
        ResponseEntity<Map<String, Object>> health = get("/actuator/health");

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).containsEntry("status", "UP");
        assertThat((Map<String, Object>) health.getBody().get("components"))
                .containsKeys("paymentGateway", "diskSpace", "livenessState", "readinessState");
    }

    @Test
    void aDownDependencyMakesHealthAndReadinessDownButNotLiveness() {
        paymentGateway.setReachable(false);

        ResponseEntity<Map<String, Object>> health = get("/actuator/health");
        ResponseEntity<Map<String, Object>> readiness = get("/actuator/health/readiness");
        ResponseEntity<Map<String, Object>> liveness = get("/actuator/health/liveness");

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);   // 503 -> load balancer stops routing
        assertThat(health.getBody()).containsEntry("status", "DOWN");
        assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE); // pod taken out of the Service
        assertThat(liveness.getStatusCode()).isEqualTo(HttpStatus.OK);                    // ...but NOT restarted
        assertThat(liveness.getBody()).containsEntry("status", "UP");
    }

    @Test
    void infoShowsCustomAndJavaDetails() {
        Map<String, Object> info = get("/actuator/info").getBody();

        assertThat(info).containsKeys("app", "java");
        assertThat((Map<String, Object>) info.get("app")).containsEntry("owner", "team-orders");
    }
}
