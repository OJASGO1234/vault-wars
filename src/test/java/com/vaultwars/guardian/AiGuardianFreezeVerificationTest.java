package com.vaultwars.guardian;

import com.vaultwars.AbstractIntegrationTest;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountAdminService;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.account.AccountStatus;
import com.vaultwars.arena.HeistRoundRepository;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.fraud.FraudAlert;
import com.vaultwars.fraud.FraudAlertRepository;
import com.vaultwars.fraud.ReviewRequest;
import com.vaultwars.transfer.Transfer;
import com.vaultwars.transfer.TransferEvent;
import com.vaultwars.transfer.TransferRepository;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The AI's FREEZE claim is re-checked numerically in Java. The model is mocked: no Gemini calls. */
class AiGuardianFreezeVerificationTest extends AbstractIntegrationTest {

    @Autowired GuardianDataService data;
    @Autowired AccountAdminService adminService;
    @Autowired FraudAlertRepository alertRepository;
    @Autowired HeistRoundRepository roundRepository;
    @Autowired MuleWatchlist watchlist;
    @Autowired AccountRepository accountRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired TransferRepository transferRepository;

    @BeforeEach
    void clearWatchlist() {
        watchlist.clear();
    }

    private Account account(String balance, Instant createdAt) {
        var owner = customerRepository.save(new com.vaultwars.customer.Customer(
                "Owner", "ai-" + UUID.randomUUID() + "@test.dev", "x"));
        Account a = new Account(owner, new BigDecimal(balance));
        a.setCreatedAt(createdAt);
        return accountRepository.save(a);
    }

    private Account sender(String balance) {
        return account(balance, Instant.now().minus(Duration.ofDays(90)));
    }

    private Account fresh() {
        return account("0", Instant.now());
    }

    private void transfer(Account from, Account to, String amount) {
        transferRepository.save(new Transfer(from, to, new BigDecimal(amount)));
    }

    /** Runs the guardian with a mocked model that always answers FREEZE for the receiver with a (false) claim. */
    private String review(Account from, Account to, String amount) {
        ChatModel model = mock(ChatModel.class);
        String reply = "{\"verdict\":\"FREEZE\",\"freezeAccountIds\":[" + to.getId() + "],"
                + "\"explanation\":\"received 900.00, which is over 30% of the established sender's funds\"}";
        when(model.chat(anyString())).thenReturn(reply);
        @SuppressWarnings("unchecked")
        ObjectProvider<ChatModel> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(model);

        AiGuardian guardian = new AiGuardian(provider, data, adminService, alertRepository, roundRepository,
                json, watchlist, true, 0, 0, 3);
        guardian.init();
        guardian.handle(new ReviewRequest(
                TransferEvent.success(from.getId(), to.getId(), new BigDecimal(amount)), 70, List.of("rule signal")));

        List<FraudAlert> alerts = alertRepository.findAll().stream()
                .filter(a -> "AI_GUARDIAN".equals(a.getSource()) && from.getId().equals(a.getAccountId())).toList();
        assertThat(alerts).hasSize(1);
        return alerts.get(0).getReasons();
    }

    private AccountStatus status(Account a) {
        return accountRepository.findById(a.getId()).orElseThrow().getStatus();
    }

    @Test
    void falseThirtyPercentClaimWithSingleTransferIsRefused() {
        Account s = sender("50000.00");
        Account r = fresh();
        transfer(s, r, "900.00");

        String text = review(s, r, "900.00");

        assertThat(status(r)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(text).contains("[freeze " + r.getId() + ": REFUSED - claim not supported: share 1.8%, 1 transfers]")
                .contains("[java check: " + s.getId() + "->" + r.getId() + " 900.00 in 10 min, 1.8% of funds, 1 transfers -> no signal]");
    }

    @Test
    void twoTransfersToNewAccountAreAllowedViaSignalB() {
        Account s = sender("50000.00");
        Account r = fresh();
        transfer(s, r, "450.00");
        transfer(s, r, "450.00");

        String text = review(s, r, "450.00");

        assertThat(status(r)).isEqualTo(AccountStatus.FROZEN);
        assertThat(text).contains("1.8% of funds, 2 transfers -> signal b]")
                .contains("[freeze " + r.getId() + ": FROZEN]");
    }

    @Test
    void realThirtyFivePercentShareIsAllowedViaSignalA() {
        Account s = sender("65000.00");
        Account r = fresh();
        transfer(s, r, "35000.00"); // base = 65000 + 35000 = 100000 -> 35%

        String text = review(s, r, "35000.00");

        assertThat(status(r)).isEqualTo(AccountStatus.FROZEN);
        assertThat(text).contains("35000.00 in 10 min, 35.0% of funds, 1 transfers -> signal a]")
                .contains("[freeze " + r.getId() + ": FROZEN]");
    }
}
