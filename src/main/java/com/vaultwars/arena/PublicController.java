package com.vaultwars.arena;

import com.vaultwars.account.AccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Read-only spectator API (permitAll in SecurityConfig, rate limited). Same data as the admin scoreboard,
 * but all free text is scrubbed: only the arena's own synthetic identities (sim-N@vault.dev and
 * mule-xxxxxxxx@shadow.test) may appear; any line mentioning another email is dropped, and guardian
 * decisions about accounts that do not belong to the arena are omitted (they could expose a real customer).
 */
@RestController
@RequestMapping("/public/rounds")
@RequiredArgsConstructor
public class PublicController {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+");
    private static final Pattern SYNTHETIC =
            Pattern.compile("(?i)sim-\\d+@vault\\.dev|mule-[0-9a-f]{8}@shadow\\.test");
    private static final Pattern DECISION_ACCOUNT = Pattern.compile("^account (\\d{1,18}) ");
    private static final String REDACTED = "[redacted]";

    private final ArenaService arenaService;
    private final HeistRoundRepository roundRepository;
    private final AccountRepository accountRepository;
    private final com.vaultwars.simulator.CustomerSimulator simulator;

    /** Round detail without internals (no ids, no raw entity). */
    public record PublicRound(int roundNumber, Instant startedAt, Instant finishedAt, BigDecimal victimStartBalance,
                              BigDecimal stolenAmount, BigDecimal frozenMoney, int muleCount, int innocentFreezes,
                              BigDecimal attackerScore, BigDecimal defenderScore, String actionLog,
                              String guardianDecisions, String agentSummary, String attackerLessons,
                              String guardianLessons) {}

    @GetMapping
    public List<ArenaController.RoundSummary> list() {
        return roundRepository.findAllByOrderByRoundNumberDesc().stream()
                .map(ArenaController.RoundSummary::from).toList();
    }

    @GetMapping("/{number}")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<?> get(@PathVariable int number) {
        var saved = roundRepository.findByRoundNumber(number);
        if (saved.isPresent()) {
            return ResponseEntity.ok(toPublic(saved.get()));
        }
        int running = roundRepository.findTopByOrderByRoundNumberDesc().map(r -> r.getRoundNumber() + 1).orElse(1);
        if (arenaService.isRoundRunning() && number == running) {
            return ResponseEntity.ok(Map.of("roundNumber", number, "status", "RUNNING"));
        }
        return ResponseEntity.notFound().build();
    }

    private PublicRound toPublic(HeistRound r) {
        return new PublicRound(r.getRoundNumber(), r.getStartedAt(), r.getFinishedAt(), r.getVictimStartBalance(),
                r.getStolenAmount(), r.getFrozenMoney(), r.getMuleCount(), r.getInnocentFreezes(),
                r.getAttackerScore(), r.getDefenderScore(),
                scrubLines(r.getActionLog(), false), scrubLines(r.getGuardianDecisions(), true),
                scrubText(r.getAgentSummary()), scrubLines(r.getAttackerLessons(), false),
                scrubLines(r.getGuardianLessons(), false));
    }

    /** Keeps a line only if every email in it is a synthetic arena one. */
    private String scrubLines(String text, boolean decisions) {
        if (text == null) return null;
        text = simulator.redactSecrets(text);
        return text.lines()
                .filter(line -> !decisions || isArenaAccount(line))
                .map(line -> hasForeignEmail(line) ? REDACTED : line)
                .collect(Collectors.joining("\n"));
    }

    /** Free text (the attacker's summary): redact each foreign email in place. */
    private String scrubText(String text) {
        if (text == null) return null;
        Matcher m = EMAIL.matcher(simulator.redactSecrets(text));
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(SYNTHETIC.matcher(m.group()).matches() ? m.group() : REDACTED));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private boolean hasForeignEmail(String line) {
        Matcher m = EMAIL.matcher(line);
        while (m.find()) {
            if (!SYNTHETIC.matcher(m.group()).matches()) return true;
        }
        return false;
    }

    /** Decision lines look like "account 14 verdict FREEZE: ..."; keep only sim/mule accounts. */
    private boolean isArenaAccount(String line) {
        Matcher m = DECISION_ACCOUNT.matcher(line);
        if (!m.find()) return false;
        return accountRepository.findById(Long.parseLong(m.group(1)))
                .map(a -> SYNTHETIC.matcher(a.getOwner().getEmail()).matches())
                .orElse(false);
    }
}
