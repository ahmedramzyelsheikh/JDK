package com.jdk.release.features;

import com.jdk.release.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.springframework.stereotype.Component;

/**
 * Percentage rollout (progressive delivery): deploy the code switched off, then turn it on for 1%, 10%, 50%,
 * 100% of users by changing configuration, not by redeploying. Rolling back is setting the number to 0.
 *
 * <p>Each user gets a stable bucket 0..99 from a hash of (feature, user), so:
 * <ul>
 *   <li>the same user always sees the same variant (no flickering between requests or instances)</li>
 *   <li>raising the percentage only ADDS users; nobody who already had the feature loses it</li>
 *   <li>different features use different buckets, so the same 10% of users aren't the guinea pigs for everything</li>
 * </ul>
 */
@Component
public class FeatureFlags {

    private final AppProperties properties;

    public FeatureFlags(AppProperties properties) {
        this.properties = properties;
    }

    public boolean isEnabled(String feature, String userId) {
        int percentage = properties.rollout().getOrDefault(feature, 0);
        return bucket(feature, userId) < percentage;
    }

    static int bucket(String feature, String userId) {
        CRC32 crc = new CRC32();                                  // stable across JVMs and restarts (unlike identity hashes)
        crc.update((feature + ':' + userId).getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 100);
    }
}
