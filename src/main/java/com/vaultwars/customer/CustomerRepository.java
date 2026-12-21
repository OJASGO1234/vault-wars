package com.vaultwars.customer;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * REPOSITORY layer: talks to the database.
 * You write only the interface; Spring Data generates the implementation.
 * JpaRepository already gives you save(), findById(), findAll(), deleteById()...
 *
 * findByEmail is a "derived query": Spring reads the method name and
 * writes `SELECT * FROM customers WHERE email = ?` for you.
 *
 * Optional<Customer> = "maybe a customer, maybe nothing" (no null checks).
 */
public interface CustomerRepository extends JpaRepository<Customer, Long> {
    Optional<Customer> findByEmail(String email);
    boolean existsByEmail(String email);

    // Same idea as AccountRepository.backdate, for the simulator's fake customers.
    @Modifying
    @Transactional
    @Query("update Customer c set c.createdAt = :ts where c.email like 'sim-%@vault.dev' and c.createdAt > :ts")
    int backdateSimCustomers(@Param("ts") java.time.Instant ts);
}
