package com.vaultwars.transfer;

import com.vaultwars.AbstractIntegrationTest;
import com.vaultwars.account.AccountAdminService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TransferApiTest extends AbstractIntegrationTest {

    @Autowired AccountAdminService adminService;

    private ResultActions transfer(Customer as, long from, long to, String amount) throws Exception {
        return mvc.perform(post("/transfers").header("Authorization", "Bearer " + as.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":" + amount + "}"));
    }

    private static void assertMoney(BigDecimal actual, String expected) {
        assertThat(actual).isEqualByComparingTo(new BigDecimal(expected));
    }

    @Test
    void successfulTransferMovesMoneyExactly() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "1000.00");
        long b = openAccount(bob, "10.50");

        // NOTE: the API answers 201 Created for a transfer (TransferController), not 200.
        transfer(alice, a, b, "250.25").andExpect(status().isCreated());

        assertMoney(balance(alice, a), "749.75");
        assertMoney(balance(bob, b), "260.75");
    }

    @Test
    void sameAccountReturns422() throws Exception {
        Customer alice = register();
        long a = openAccount(alice, "100.00");
        transfer(alice, a, a, "10.00").andExpect(status().isUnprocessableEntity());
        assertMoney(balance(alice, a), "100.00");
    }

    @Test
    void amountAboveLimitReturns422() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "900000.00");
        long b = openAccount(bob, "0");
        transfer(alice, a, b, "50000.01").andExpect(status().isUnprocessableEntity());
        assertMoney(balance(alice, a), "900000.00");
    }

    @Test
    void insufficientFundsReturns422AndLeavesBalancesUnchanged() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "100.00");
        long b = openAccount(bob, "5.00");

        transfer(alice, a, b, "100.01").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("Insufficient funds"));

        assertMoney(balance(alice, a), "100.00");
        assertMoney(balance(bob, b), "5.00");
    }

    @Test
    void zeroOrNegativeAmountReturns400() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "100.00");
        long b = openAccount(bob, "0");
        transfer(alice, a, b, "0").andExpect(status().isBadRequest());
        transfer(alice, a, b, "-5.00").andExpect(status().isBadRequest());
        assertMoney(balance(alice, a), "100.00");
    }

    @Test
    void transferFromSomeoneElsesAccountReturns403() throws Exception {
        Customer alice = register();
        Customer mallory = register();
        long a = openAccount(alice, "100.00");
        long m = openAccount(mallory, "0");

        transfer(mallory, a, m, "50.00").andExpect(status().isForbidden());

        assertMoney(balance(alice, a), "100.00");
        assertMoney(balance(mallory, m), "0");
    }

    @Test
    void readingAnotherCustomersAccountReturns403() throws Exception {
        Customer alice = register();
        Customer mallory = register();
        long a = openAccount(alice, "100.00");
        mvc.perform(get("/accounts/" + a).header("Authorization", "Bearer " + mallory.token()))
                .andExpect(status().isForbidden());
    }

    @Test
    void transferFromFrozenAccountReturns403AndStaysVague() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "100.00");
        long b = openAccount(bob, "0");
        adminService.freeze(a, "test", "test");

        // Same vague message whichever side is frozen: it must not reveal WHICH account is frozen.
        transfer(alice, a, b, "10.00").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Account is frozen"));
        assertMoney(balance(alice, a), "100.00");
        assertMoney(balance(bob, b), "0");
    }

    @Test
    void transferToFrozenAccountReturns403() throws Exception {
        Customer alice = register();
        Customer bob = register();
        long a = openAccount(alice, "100.00");
        long b = openAccount(bob, "0");
        adminService.freeze(b, "test", "test");
        transfer(alice, a, b, "10.00").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Account is frozen"));
        assertMoney(balance(alice, a), "100.00");
    }
}
