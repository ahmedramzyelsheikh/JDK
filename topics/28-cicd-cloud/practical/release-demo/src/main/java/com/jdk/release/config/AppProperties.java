package com.jdk.release.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 12-factor configuration: the SAME artifact runs in every environment; only these values change.
 * They come from application.properties (defaults for local runs) and are overridden by environment
 * variables in containers: APP_ENVIRONMENT=prod, APP_REGION=eu-west-1 (relaxed binding).
 * Invalid values stop the application at startup instead of failing later in production traffic.
 */
@Validated
@ConfigurationProperties("app")
public record AppProperties(
        @NotNull Environment environment,
        @NotBlank String region,
        /* feature name -> percentage of users who get it (0..100) */
        Map<String, @Min(0) @Max(100) Integer> rollout) {

    public enum Environment { DEV, STAGING, PROD }

    public AppProperties {
        rollout = rollout == null ? Map.of() : Map.copyOf(rollout);
    }
}
