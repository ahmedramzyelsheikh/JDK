package com.jdk.release;

import static com.jdk.release.YamlFiles.at;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * "Policy as code" for the GitHub Actions workflows: rules a reviewer would otherwise have to remember.
 * Note: YAML 1.1 parsers read the key `on` as the boolean true, so these checks never rely on it.
 */
class WorkflowPolicyTest {

    static Stream<String> workflows() throws IOException {
        try (Stream<Path> files = Files.list(YamlFiles.PRACTICAL.resolve("github/workflows"))) {
            return files.map(p -> "github/workflows/" + p.getFileName()).sorted().toList().stream();
        }
    }

    @SuppressWarnings("unchecked")
    static Stream<Map<String, Object>> steps(Map<String, Object> workflow) {
        Map<String, Map<String, Object>> jobs = at(workflow, "jobs");
        return jobs.values().stream().flatMap(job -> ((List<Map<String, Object>>) job.get("steps")).stream());
    }

    @ParameterizedTest
    @MethodSource("workflows")
    void tokenPermissionsAreReadOnlyByDefault(String file) {
        Map<String, Object> workflow = YamlFiles.load(file);

        assertThat(workflow).containsKey("permissions");
        assertThat((Map<String, Object>) at(workflow, "permissions")).containsEntry("contents", "read");
    }

    @ParameterizedTest
    @MethodSource("workflows")
    void everyActionIsPinnedToAVersionOrCommit(String file) {
        // @main / @master can change under you (and has been used for supply-chain attacks); a full SHA is safest
        assertThat(steps(YamlFiles.load(file)).map(s -> (String) s.get("uses")).filter(u -> u != null))
                .isNotEmpty()
                .allMatch(uses -> uses.matches("[\\w.-]+/[\\w./-]+@(v\\d+(\\.\\d+){0,2}|[0-9a-f]{40})"), "pinned");
    }

    @ParameterizedTest
    @MethodSource("workflows")
    void untrustedValuesNeverGetPastedIntoScripts(String file) {
        assertThat(steps(YamlFiles.load(file)).map(s -> (String) s.get("run")).filter(r -> r != null))
                .noneMatch(run -> run.matches("(?s).*\\$\\{\\{\\s*(inputs|github\\.event|secrets)\\..*"));
    }

    @ParameterizedTest
    @MethodSource("workflows")
    void everyJobHasATimeout(String file) {
        Map<String, Map<String, Object>> jobs = at(YamlFiles.load(file), "jobs");

        assertThat(jobs.values()).allMatch(job -> job.containsKey("timeout-minutes"));   // default is 6 hours
    }

    @Test
    void imagesArePublishedOnlyAfterTestsPass() {
        Map<String, Object> ci = YamlFiles.load("github/workflows/ci.yml");

        assertThat((String) at(ci, "jobs.image.needs")).isEqualTo("test");
        assertThat((String) at(ci, "jobs.image.permissions.packages")).isEqualTo("write");   // only this job may push
        assertThat((Map<String, Object>) at(ci, "jobs.test")).doesNotContainKey("permissions");
    }

    @Test
    void productionDeploysOnlyAfterStagingAndBehindAnEnvironment() {
        Map<String, Object> deploy = YamlFiles.load("github/workflows/deploy.yml");

        assertThat((String) at(deploy, "jobs.production.needs")).isEqualTo("staging");
        assertThat((String) at(deploy, "jobs.production.environment.name")).isEqualTo("production");
        assertThat((Boolean) at(deploy, "concurrency.cancel-in-progress")).isFalse();     // never stop a deploy half-way
    }
}
