package com.jdk.release;

import static com.jdk.release.YamlFiles.at;
import static org.assertj.core.api.Assertions.assertThat;

import com.jdk.release.config.AppProperties.Environment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;

/**
 * Contract between the Kubernetes manifests and the application: catches the mistakes that otherwise only show up
 * as a failed rollout (probe on a path that doesn't exist, env var that doesn't bind, pod killed during shutdown).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class KubernetesManifestTest {

    final Map<String, Object> deployment = YamlFiles.load("k8s/deployment.yaml");
    final Map<String, Object> pod = at(deployment, "spec.template.spec");
    final Map<String, Object> container = at(pod, "containers.0");

    @Value("${local.server.port}")
    int port;

    @Autowired
    ConfigurableEnvironment environment;

    RestClient http;

    @BeforeEach
    void client() {
        http = RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> true, (request, response) -> { })
                .build();
    }

    @Test
    void everyProbePathIsServedByTheApplication() {
        for (String probe : List.of("startupProbe", "livenessProbe", "readinessProbe")) {
            String path = at(container, probe + ".httpGet.path");

            HttpStatusCode status = http.get().uri(path).retrieve().toBodilessEntity().getStatusCode();

            assertThat(status.value()).as("%s %s", probe, path).isEqualTo(200);
        }
        assertThat((String) at(container, "livenessProbe.httpGet.path"))
                .as("liveness and readiness answer different questions")
                .isNotEqualTo(at(container, "readinessProbe.httpGet.path"));
    }

    @Test
    void probesAndServiceUseTheNamedContainerPort() {
        assertThat((String) at(container, "ports.0.name")).isEqualTo("http");
        assertThat((Integer) at(container, "ports.0.containerPort"))
                .as("the port the packaged app listens on (tests override server.port with a random one)")
                .isEqualTo(packagedServerPort());
        assertThat((String) at(container, "readinessProbe.httpGet.port")).isEqualTo("http");
        assertThat((String) at(YamlFiles.load("k8s/service.yaml"), "spec.ports.0.targetPort")).isEqualTo("http");
    }

    @Test
    void configMapVariablesBindToTheApplicationsProperties() {
        Map<String, Object> data = at(YamlFiles.load("k8s/configmap.yaml"), "data");
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new SystemEnvironmentPropertySource("configmap", data));   // exactly how env vars are read
        Binder binder = new Binder(ConfigurationPropertySources.from(sources));

        assertThat(binder.bind("app.environment", Environment.class).get()).isEqualTo(Environment.PROD);
        assertThat(binder.bind("app.region", String.class).get()).isEqualTo("eu-west-1");
        assertThat(binder.bind("management.endpoints.web.exposure.include", Bindable.listOf(String.class)).get())
                .containsExactly("health", "info");
    }

    @Test
    void gracefulShutdownFinishesBeforeKubernetesKillsThePod() {
        int grace = at(pod, "terminationGracePeriodSeconds");
        int preStopSleep = at(container, "lifecycle.preStop.sleep.seconds");
        Duration springShutdown = environment.getProperty("spring.lifecycle.timeout-per-shutdown-phase", Duration.class);

        // SIGTERM arrives after preStop; Spring then has up to timeout-per-shutdown-phase; then SIGKILL at `grace`
        assertThat(preStopSleep + springShutdown.toSeconds()).isLessThan(grace);
        assertThat(environment.getProperty("server.shutdown")).isEqualTo("graceful");
    }

    @Test
    void rollingUpdatesAndDisruptionsNeverDropBelowCapacity() {
        int replicas = at(deployment, "spec.replicas");
        int pdbMin = at(YamlFiles.load("k8s/pdb.yaml"), "spec.minAvailable");
        int hpaMin = at(YamlFiles.load("k8s/hpa.yaml"), "spec.minReplicas");

        assertThat(replicas).isGreaterThanOrEqualTo(2);
        assertThat((Integer) at(deployment, "spec.strategy.rollingUpdate.maxUnavailable")).isZero();
        assertThat(pdbMin).isLessThan(replicas);               // otherwise node drains could never evict a pod
        assertThat(hpaMin).isEqualTo(replicas);               // the autoscaler must not undercut the Deployment
    }

    @Test
    void containerFollowsProductionHygiene() {
        String image = at(container, "image");
        assertThat(image).contains(":").doesNotEndWith(":latest");

        assertThat((Boolean) at(pod, "securityContext.runAsNonRoot")).isTrue();
        assertThat((Object) at(pod, "securityContext.runAsUser")).isInstanceOf(Integer.class);
        assertThat((Boolean) at(container, "securityContext.allowPrivilegeEscalation")).isFalse();
        assertThat((Boolean) at(container, "securityContext.readOnlyRootFilesystem")).isTrue();
        List<Map<String, Object>> mounts = at(container, "volumeMounts");
        assertThat(mounts).extracting(m -> m.get("mountPath")).contains("/tmp");

        assertThat((String) at(container, "resources.requests.memory"))
                .isEqualTo(at(container, "resources.limits.memory"));
        assertThat(Stream.of("cpu", "memory")).allMatch(r -> ((Map<?, ?>) at(container, "resources.requests")).containsKey(r));
    }

    static int packagedServerPort() {
        try (var in = KubernetesManifestTest.class.getResourceAsStream("/application.properties")) {
            Properties properties = new Properties();
            properties.load(in);
            return Integer.parseInt(properties.getProperty("server.port", "8080"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
