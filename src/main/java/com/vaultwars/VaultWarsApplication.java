package com.vaultwars;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point. @SpringBootApplication tells Spring to scan this package
 * (and sub-packages) for @RestController, @Service, @Repository, @Entity
 * classes and wire them together. That wiring is "dependency injection".
 */
@SpringBootApplication
@EnableScheduling // needed for the @Scheduled tick of the customer simulator
public class VaultWarsApplication {
    public static void main(String[] args) {
        SpringApplication.run(VaultWarsApplication.class, args);
    }
}
