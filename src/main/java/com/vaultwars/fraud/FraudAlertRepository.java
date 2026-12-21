package com.vaultwars.fraud;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FraudAlertRepository extends JpaRepository<FraudAlert, Long> {

    // Derived query: newest 50 alerts, enough for an admin dashboard without paging.
    List<FraudAlert> findTop50ByOrderByCreatedAtDesc();

    List<FraudAlert> findTop5ByAccountIdOrderByCreatedAtDesc(Long accountId);

    // Used by the heist report: alerts raised during a run, per source (RULES / AI_GUARDIAN).
    long countByCreatedAtAfterAndSource(java.time.Instant after, String source);

    // Used by the arena: the Guardian's decisions during one round, oldest first.
    List<FraudAlert> findByCreatedAtAfterAndSourceOrderByCreatedAtAsc(java.time.Instant after, String source);
}
