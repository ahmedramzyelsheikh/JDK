package com.jdk.obs;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * An order API that is easy to observe: health checks, custom metrics, traces and structured logs.
 * Run it, then open http://localhost:8080/actuator, /actuator/health, /actuator/prometheus.
 */
@SpringBootApplication
public class ObservabilityApplication {

    public static void main(String[] args) {
        SpringApplication.run(ObservabilityApplication.class, args);
    }
}
