package com.vaultwars.transfer;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TransferRepository extends JpaRepository<Transfer, Long> {
    // Every transfer where this account sent OR received money, newest first
    List<Transfer> findByFromAccountIdOrToAccountIdOrderByCreatedAtDesc(Long fromId, Long toId);

    // Same, capped at 20 rows: enough context for the AI Guardian without flooding its prompt.
    List<Transfer> findTop20ByFromAccountIdOrToAccountIdOrderByCreatedAtDesc(Long fromId, Long toId);

    // Facts for the AI Guardian: recent outflow / inflow of an account, and payment history between two accounts.
    List<Transfer> findByFromAccountIdAndCreatedAtAfter(Long fromId, java.time.Instant after);

    List<Transfer> findByToAccountIdAndCreatedAtAfter(Long toId, java.time.Instant after);

    // Mule sweep: distinct accounts that received money from this sender since a point in time.
    @org.springframework.data.jpa.repository.Query(
            "select distinct t.toAccount.id from Transfer t where t.fromAccount.id = :fromId and t.createdAt > :after")
    List<Long> findDistinctReceiverIdsSince(@org.springframework.data.repository.query.Param("fromId") Long fromId,
                                            @org.springframework.data.repository.query.Param("after") java.time.Instant after);

    long countByFromAccountIdAndToAccountId(Long fromId, Long toId);
}
