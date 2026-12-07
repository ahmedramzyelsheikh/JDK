package com.jdk.release;

import static org.assertj.core.api.Assertions.assertThat;

import com.jdk.release.config.AppProperties;
import com.jdk.release.config.AppProperties.Environment;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Fail fast: a bad deployment configuration must stop the pod at startup (and fail the rollout), not hours later. */
class ConfigurationTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AppProperties.class)
    static class Config {
    }

    final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void validConfigurationBindsWithRelaxedNames() {
        runner.withPropertyValues("app.environment=prod", "app.region=eu-west-1", "app.rollout.beta-checkout=25")
                .run(context -> {
                    AppProperties app = context.getBean(AppProperties.class);
                    assertThat(app.environment()).isEqualTo(Environment.PROD);   // "prod" -> enum PROD
                    assertThat(app.rollout()).containsEntry("beta-checkout", 25);
                });
    }

    @Test
    void missingRequiredValueStopsStartup() {
        runner.withPropertyValues("app.region=eu-west-1")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("environment"));
    }

    @Test
    void unknownEnvironmentNameStopsStartup() {
        runner.withPropertyValues("app.environment=production", "app.region=eu-west-1")   // typo-like value
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rolloutAboveHundredPercentStopsStartup() {
        runner.withPropertyValues("app.environment=prod", "app.region=eu-west-1", "app.rollout.beta-checkout=150")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("rollout"));
    }
}
