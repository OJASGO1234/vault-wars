package com.vaultwars.arena;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Admin API for scored rounds (ADMIN-only via SecurityConfig /admin/**). */
@RestController
@RequestMapping("/admin/rounds")
@RequiredArgsConstructor
public class ArenaController {

    private final ArenaService arenaService;
    private final HeistRoundRepository roundRepository;

    /** Compact view for the list: scores and counts only, no long texts. */
    public record RoundSummary(int number, Instant startedAt, BigDecimal attackerScore, BigDecimal defenderScore,
                               BigDecimal stolenAmount, BigDecimal frozenMoney, int muleCount, int innocentFreezes) {
        static RoundSummary from(HeistRound r) {
            return new RoundSummary(r.getRoundNumber(), r.getStartedAt(), r.getAttackerScore(),
                    r.getDefenderScore(), r.getStolenAmount(), r.getFrozenMoney(), r.getMuleCount(), r.getInnocentFreezes());
        }
    }

    @PostMapping("/start")
    public ResponseEntity<Map<String, String>> start() {
        try {
            if (!arenaService.start()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("status", "ALREADY_RUNNING"));
            }
        } catch (IllegalStateException e) {
            // No Gemini key configured: neither attacker nor guardian AI can run.
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "RUNNING"));
    }

    @GetMapping
    public List<RoundSummary> list() {
        return roundRepository.findAllByOrderByRoundNumberDesc().stream().map(RoundSummary::from).toList();
    }

    @GetMapping("/{number}")
    public ResponseEntity<?> get(@PathVariable int number) {
        var saved = roundRepository.findByRoundNumber(number);
        if (saved.isPresent()) {
            return ResponseEntity.ok(saved.get());
        }
        // The round being played is saved only when it finishes; its number is the next free one.
        int running = roundRepository.findTopByOrderByRoundNumberDesc().map(r -> r.getRoundNumber() + 1).orElse(1);
        if (arenaService.isRoundRunning() && number == running) {
            return ResponseEntity.ok(Map.of("roundNumber", number, "status", "RUNNING"));
        }
        return ResponseEntity.notFound().build();
    }
}
