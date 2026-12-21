package com.vaultwars.admin;

import com.vaultwars.customer.Customer;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.customer.Role;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Public registration only creates CUSTOMERs, so without this nobody could ever call /admin/**.
 * The admin is taken from environment variables (never hard-coded in the repo) and created or
 * promoted at startup. Skipped entirely when the variables are not set.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class AdminBootstrap implements ApplicationRunner {

    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.admin.email:}")
    private String adminEmail;

    @Value("${app.admin.password:}")
    private String adminPassword;

    @Override
    public void run(ApplicationArguments args) {
        if (adminEmail.isBlank() || adminPassword.isBlank()) {
            log.info("Admin bootstrap skipped: ADMIN_EMAIL / ADMIN_PASSWORD not set");
            return;
        }
        Customer admin = customerRepository.findByEmail(adminEmail).orElse(null);
        if (admin == null) {
            admin = new Customer("Admin", adminEmail, passwordEncoder.encode(adminPassword));
        }
        admin.setRole(Role.ADMIN);
        customerRepository.save(admin);
        log.info("Admin account ready: {}", adminEmail);
    }
}
