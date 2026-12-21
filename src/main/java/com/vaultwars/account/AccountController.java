package com.vaultwars.account;

import com.vaultwars.account.AccountDtos.AccountResponse;
import com.vaultwars.account.AccountDtos.OpenAccountRequest;
import com.vaultwars.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * CONTROLLER layer: receives HTTP requests, calls the service, returns JSON.
 * No business rules here; keep controllers thin.
 */
@RestController
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;

    /** POST /accounts -> 201. The owner is the caller, taken from the JWT, never from the request body. */
    @PostMapping
    public ResponseEntity<AccountResponse> open(@Valid @RequestBody OpenAccountRequest req,
                                                @AuthenticationPrincipal CurrentUser me) {
        Account account = accountService.open(me.id(), req.openingBalance());
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountResponse.from(account));
    }

    /** GET /accounts/5 -> 200, 403 "Not your account", or 404 */
    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable Long id, @AuthenticationPrincipal CurrentUser me) {
        return AccountResponse.from(accountService.getOwned(id, me));
    }

    /** GET /accounts -> only MY accounts (no customerId parameter, so nobody can ask for someone else's). */
    @GetMapping
    public List<AccountResponse> mine(@AuthenticationPrincipal CurrentUser me) {
        return accountService.forCustomer(me.id()).stream()
                .map(AccountResponse::from)
                .toList();
    }
}
