package com.vaultwars.account;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {
    // SELECT * FROM accounts WHERE customer_id = ?
    List<Account> findByOwnerId(Long customerId);

    long countByOwnerId(Long customerId);

    // Returns only the owner's id, so callers outside a transaction avoid lazy-loading the owner.
    @Query("select a.owner.id from Account a where a.id = :id")
    Optional<Long> findOwnerIdById(@Param("id") Long id);

    @Query("select count(a) > 0 from Account a where a.id = :id and a.owner.role = com.vaultwars.customer.Role.ADMIN")
    boolean isOwnedByAdmin(@Param("id") Long id);

    // created_at is insert-only in JPA, so the arena reset backdates sim accounts with a bulk update.
    // Only moves dates further into the past (createdAt > ts), never forward.
    @Modifying
    @Transactional
    @Query("update Account a set a.createdAt = :ts where a.id in :ids and a.createdAt > :ts")
    int backdate(@Param("ids") java.util.Collection<Long> ids, @Param("ts") java.time.Instant ts);
}
