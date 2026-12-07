package com.jdk.release;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** A service built to be deployed: versioned, configured from the environment, probe-ready, flag-guarded. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ReleaseDemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReleaseDemoApplication.class, args);
    }
}
