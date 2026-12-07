package com.jdk.release;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

/** "Which version and commit is running?" answered by the service itself. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ReleaseEndpointTest {

    static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() { };

    @Value("${local.server.port}")
    int port;

    RestClient http;

    @BeforeEach
    void client() {
        http = RestClient.create("http://localhost:" + port);
    }

    @Test
    void releaseEndpointShowsVersionCommitAndEnvironment() {
        Map<String, Object> release = http.get().uri("/api/release").retrieve().body(JSON);

        assertThat(release)
                .containsEntry("version", "1.0.0-SNAPSHOT")             // from META-INF/build-info.properties
                .containsEntry("environment", "dev")                   // application.properties default
                .containsEntry("region", "local");
        assertThat((String) release.get("commit")).matches("[0-9a-f]{7}|unknown");   // git.properties, if built from Git
    }

    @Test
    void actuatorInfoIncludesBuildDetails() {
        Map<String, Object> info = http.get().uri("/actuator/info").retrieve().body(JSON);

        assertThat(YamlFiles.<String>at(info, "build.version")).isEqualTo("1.0.0-SNAPSHOT");
        assertThat(YamlFiles.<String>at(info, "build.artifact")).isEqualTo("release-demo");
    }

    @Test
    void theFeatureFlagDecidesTheCheckoutVariantPerUser() {
        Map<String, Object> first = http.get().uri("/api/checkout?userId=alice").retrieve().body(JSON);
        Map<String, Object> again = http.get().uri("/api/checkout?userId=alice").retrieve().body(JSON);

        assertThat(first.get("variant")).isIn("beta", "classic").isEqualTo(again.get("variant"));
    }
}
