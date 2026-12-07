package com.jdk.release;

import static org.assertj.core.api.Assertions.assertThat;

import com.jdk.release.config.AppProperties;
import com.jdk.release.config.AppProperties.Environment;
import com.jdk.release.features.FeatureFlags;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Percentage rollouts: the properties that make it safe to turn a feature on gradually. */
class FeatureFlagsTest {

    static final Set<String> USERS = IntStream.range(0, 10_000).mapToObj(i -> "user-" + i).collect(Collectors.toSet());

    static FeatureFlags flags(Map<String, Integer> rollout) {
        return new FeatureFlags(new AppProperties(Environment.PROD, "eu-west-1", rollout));
    }

    static Set<String> usersWith(FeatureFlags flags, String feature) {
        return USERS.stream().filter(user -> flags.isEnabled(feature, user)).collect(Collectors.toSet());
    }

    @Test
    void zeroPercentIsNobodyAndHundredIsEverybody() {
        assertThat(usersWith(flags(Map.of("beta-checkout", 0)), "beta-checkout")).isEmpty();
        assertThat(usersWith(flags(Map.of("beta-checkout", 100)), "beta-checkout")).hasSameSizeAs(USERS);
    }

    @Test
    void unknownFeaturesAreOff() {
        assertThat(flags(Map.of()).isEnabled("not-configured", "user-1")).isFalse();
    }

    @Test
    void aPercentageReachesRoughlyThatShareOfUsers() {
        int enabled = usersWith(flags(Map.of("beta-checkout", 10)), "beta-checkout").size();

        assertThat(enabled).isBetween(900, 1_100);                   // 10% of 10 000, give or take
    }

    @Test
    void everyInstanceGivesTheSameUserTheSameAnswer() {
        FeatureFlags podA = flags(Map.of("beta-checkout", 30));
        FeatureFlags podB = flags(Map.of("beta-checkout", 30));     // another replica, or after a restart

        assertThat(usersWith(podA, "beta-checkout")).isEqualTo(usersWith(podB, "beta-checkout"));
    }

    @Test
    void raisingThePercentageOnlyAddsUsers() {
        Set<String> at10 = usersWith(flags(Map.of("beta-checkout", 10)), "beta-checkout");
        Set<String> at25 = usersWith(flags(Map.of("beta-checkout", 25)), "beta-checkout");

        assertThat(at25).containsAll(at10);                         // nobody loses the feature they already had
    }

    @Test
    void differentFeaturesPickDifferentUsers() {
        FeatureFlags flags = flags(Map.of("beta-checkout", 10, "dark-mode", 10));

        Set<String> both = usersWith(flags, "beta-checkout");
        both.retainAll(usersWith(flags, "dark-mode"));

        assertThat(both.size()).isLessThan(300);                    // ~1% overlap (10% x 10%), not the same 10%
    }
}
