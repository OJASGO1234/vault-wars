package com.vaultwars.arena;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HeistRoundRepository extends JpaRepository<HeistRound, Long> {

    // The last 2 rounds feed the learning loop (lessons for attacker and guardian prompts).
    List<HeistRound> findTop2ByOrderByRoundNumberDesc();

    Optional<HeistRound> findTopByOrderByRoundNumberDesc();

    List<HeistRound> findAllByOrderByRoundNumberDesc();

    Optional<HeistRound> findByRoundNumber(int roundNumber);
}
