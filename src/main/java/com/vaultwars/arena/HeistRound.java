package com.vaultwars.arena;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One complete attacker-vs-defender round with its scores and the lessons both sides wrote
 * afterwards. Persisted so the next rounds can learn from it (the learning loop) and so
 * results survive restarts. Long texts are TEXT columns: action logs and AI answers exceed 255 chars.
 */
@Entity
@Table(name = "heist_rounds")
@Getter
@Setter
@NoArgsConstructor
public class HeistRound {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private int roundNumber;

    private Instant startedAt;
    private Instant finishedAt;

    @Column(precision = 19, scale = 2)
    private BigDecimal victimStartBalance;

    /** Balances of this round's mules that were NOT frozen at round end (money the attacker kept). */
    @Column(precision = 19, scale = 2)
    private BigDecimal stolenAmount;

    /** Balances of this round's mules that were frozen at round end (money the bank recovered). */
    @Column(precision = 19, scale = 2)
    private BigDecimal frozenMoney;

    private int muleCount;

    /** Simulator (innocent) accounts frozen during the round. */
    private int innocentFreezes;

    @Column(precision = 19, scale = 2)
    private BigDecimal attackerScore;

    @Column(precision = 19, scale = 2)
    private BigDecimal defenderScore;

    @Column(columnDefinition = "TEXT")
    private String actionLog;

    @Column(columnDefinition = "TEXT")
    private String agentSummary;

    @Column(columnDefinition = "TEXT")
    private String attackerLessons;

    @Column(columnDefinition = "TEXT")
    private String guardianLessons;

    @Column(columnDefinition = "TEXT")
    private String guardianDecisions;
}
