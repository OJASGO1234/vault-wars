package com.vaultwars.transfer;

import com.vaultwars.account.AccountService;
import com.vaultwars.security.CurrentUser;
import com.vaultwars.transfer.TransferDtos.TransferRequest;
import com.vaultwars.transfer.TransferDtos.TransferResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class TransferController {

    private final TransferService transferService;
    private final TransferRepository transferRepository;
    private final AccountService accountService;

    /** POST /transfers -> 201, or 401 / 403 / 404 / 422 */
    @PostMapping("/transfers")
    public ResponseEntity<TransferResponse> transfer(@Valid @RequestBody TransferRequest req,
                                                     @AuthenticationPrincipal CurrentUser me) {
        Transfer t = transferService.transfer(req.fromAccountId(), req.toAccountId(), req.amount(), me);
        return ResponseEntity.status(HttpStatus.CREATED).body(TransferResponse.from(t));
    }

    /** GET /transactions?accountId=1 -> history, only for MY accounts */
    @GetMapping("/transactions")
    public List<TransferResponse> history(@RequestParam Long accountId,
                                          @AuthenticationPrincipal CurrentUser me) {
        accountService.getOwned(accountId, me);   // 403 if not mine (we ignore the result)
        return transferRepository
                .findByFromAccountIdOrToAccountIdOrderByCreatedAtDesc(accountId, accountId)
                .stream().map(TransferResponse::from).toList();
    }
}