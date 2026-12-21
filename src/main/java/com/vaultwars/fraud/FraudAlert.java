package com.vaultwars.fraud;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Persisted result of fraud detection: which account, how risky, and why.
 * Stored in the DB (not just logged) so admins can review alerts later via /admin/alerts.
 * source/verdict are nullable so rows written before the AI Guardian existed stay valid
 * (ddl-auto=update adds the columns without touching old data).
 */
@Entity
@Table(name = "fraud_alerts")
@Getter
@NoArgsConstructor
public class FraudAlert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long accountId;

    @Column(nullable = false)
    private int riskScore;

    // AI explanations are longer than rule reasons, hence 2000.
    @Column(nullable = false, length = 2000)
    private String reasons;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** "RULES" or "AI_GUARDIAN". */
    private String source;

    /** ALLOW / FLAG / FREEZE (only set by the AI Guardian). */
    private String verdict;

    public FraudAlert(Long accountId, int riskScore, String reasons) {
        this.accountId = accountId;
        this.riskScore = riskScore;
        this.reasons = reasons;
    }

    public FraudAlert(Long accountId, int riskScore, String reasons, String source, String verdict) {
        this(accountId, riskScore, reasons);
        this.source = source;
        this.verdict = verdict;
    }
}
