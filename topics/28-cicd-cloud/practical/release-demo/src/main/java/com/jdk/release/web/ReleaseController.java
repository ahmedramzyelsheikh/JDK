package com.jdk.release.web;

import com.jdk.release.config.AppProperties;
import com.jdk.release.features.FeatureFlags;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.info.GitProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class ReleaseController {

    private final AppProperties app;
    private final FeatureFlags flags;
    private final ObjectProvider<BuildProperties> build;     // absent when the build-info goal didn't run (e.g. IDE)
    private final ObjectProvider<GitProperties> git;         // absent when built without .git (e.g. Docker)

    ReleaseController(AppProperties app, FeatureFlags flags,
                      ObjectProvider<BuildProperties> build, ObjectProvider<GitProperties> git) {
        this.app = app;
        this.flags = flags;
        this.build = build;
        this.git = git;
    }

    /** "What exactly is running here?" - the first question in every incident and after every deployment. */
    @GetMapping("/release")
    Map<String, Object> release() {
        Map<String, Object> release = new LinkedHashMap<>();
        BuildProperties b = build.getIfAvailable();
        GitProperties g = git.getIfAvailable();
        release.put("version", b == null ? "unknown" : b.getVersion());
        release.put("commit", g == null ? "unknown" : g.getShortCommitId());
        release.put("environment", app.environment().name().toLowerCase());
        release.put("region", app.region());
        return release;
    }

    @GetMapping("/checkout")
    Map<String, String> checkout(@RequestParam String userId) {
        String variant = flags.isEnabled("beta-checkout", userId) ? "beta" : "classic";
        return Map.of("userId", userId, "variant", variant);
    }
}
