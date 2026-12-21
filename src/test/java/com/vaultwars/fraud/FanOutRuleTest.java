package com.vaultwars.fraud;

import com.vaultwars.AbstractIntegrationTest;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.account.AccountStatus;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.guardian.MuleWatchlist;
import com.vaultwars.transfer.Transfer;
import com.vaultwars.transfer.TransferEvent;
import com.vaultwars.transfer.TransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Drives FraudRulesEngine.onTransferEvent directly with JSON events (no Kafka). */
class FanOutRuleTest extends AbstractIntegrationTest {

    private static final BigDecimal AMOUNT = new BigDecimal("500.00");

    @Autowired FraudRulesEngine engine;
    @Autowired AccountRepository accountRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired TransferRepository transferRepository;
    @Autowired FraudAlertRepository alertRepository;
    @Autowired MuleWatchlist watchlist;

    @BeforeEach
    void clearWatchlist() {
        watchlist.clear();
    }

    private Account account(String balance, Instant createdAt) {
        var owner = customerRepository.save(new com.vaultwars.customer.Customer(
                "Owner", "fan-" + UUID.randomUUID() + "@test.dev", "x"));
        Account a = new Account(owner, new BigDecimal(balance));
        a.setCreatedAt(createdAt); // updatable=false, but honoured on insert
        return accountRepository.save(a);
    }

    private Account established(String balance) {
        return account(balance, Instant.now().minus(Duration.ofDays(90)));
    }

    private Account fresh() {
        return account("0", Instant.now());
    }

    /** Persist the transfer (as TransferService would) and then hand the SUCCESS event to the engine. */
    private void pay(Account from, Account to) throws Exception {
        transferRepository.save(new Transfer(from, to, AMOUNT));
        engine.onTransferEvent(json.writeValueAsString(TransferEvent.success(from.getId(), to.getId(), AMOUNT)));
    }

    private AccountStatus status(Account a) {
        return accountRepository.findById(a.getId()).orElseThrow().getStatus();
    }

    private List<FraudAlert> alerts(String source, Long... accountIds) {
        List<Long> ids = List.of(accountIds);
        return alertRepository.findAll().stream()
                .filter(a -> source.equals(a.getSource()) && ids.contains(a.getAccountId())).toList();
    }

    @Test
    void threeNewPayeesAreFrozenSenderIsWatchlistedAndFourthIsCaughtByWatchlist() throws Exception {
        Account victim = established("50000.00");
        Account m1 = fresh(), m2 = fresh(), m3 = fresh(), m4 = fresh();

        pay(victim, m1);
        pay(victim, m2);
        assertThat(status(m1)).isEqualTo(AccountStatus.ACTIVE); // below the threshold: nothing yet
        assertThat(status(m2)).isEqualTo(AccountStatus.ACTIVE);
        pay(victim, m3);

        assertThat(status(m1)).isEqualTo(AccountStatus.FROZEN);
        assertThat(status(m2)).isEqualTo(AccountStatus.FROZEN);
        assertThat(status(m3)).isEqualTo(AccountStatus.FROZEN);
        assertThat(status(victim)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(watchlist.contains(victim.getId())).isTrue();

        List<FraudAlert> fanOut = alerts("GUARDIAN_FANOUT", victim.getId());
        assertThat(fanOut).hasSize(1);
        assertThat(fanOut.get(0).getReasons())
                .contains("[fan-out freeze " + m1.getId() + ": FROZEN]")
                .contains("[fan-out freeze " + m3.getId() + ": FROZEN]");

        // A later new payee is frozen by the watchlist (fan-out itself fires only once per window).
        pay(victim, m4);
        assertThat(status(m4)).isEqualTo(AccountStatus.FROZEN);
        assertThat(status(victim)).isEqualTo(AccountStatus.ACTIVE);
        List<FraudAlert> watch = alerts("GUARDIAN_WATCHLIST", m4.getId());
        assertThat(watch).hasSize(1);
        assertThat(watch.get(0).getReasons()).contains("[watchlist freeze " + m4.getId() + ": FROZEN]");
        assertThat(alerts("GUARDIAN_FANOUT", victim.getId())).hasSize(1);
    }

    @Test
    void payingEstablishedAccountsFreezesNothing() throws Exception {
        Account victim = established("50000.00");
        Account e1 = established("100.00"), e2 = established("100.00"), e3 = established("100.00");

        pay(victim, e1);
        pay(victim, e2);
        pay(victim, e3);

        for (Account a : List.of(victim, e1, e2, e3)) {
            assertThat(status(a)).isEqualTo(AccountStatus.ACTIVE);
        }
        assertThat(watchlist.contains(victim.getId())).isFalse();
        assertThat(alerts("GUARDIAN_FANOUT", victim.getId())).isEmpty();
    }

    @Test
    void twoNewPayeesIsBelowTheThreshold() throws Exception {
        Account victim = established("50000.00");
        Account m1 = fresh(), m2 = fresh();
        pay(victim, m1);
        pay(victim, m2);
        assertThat(status(m1)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(status(m2)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(watchlist.contains(victim.getId())).isFalse();
    }
}
