package com.financialapigateway.accountservice.controller;

import com.financialapigateway.accountservice.response.AccountResponse;
import com.financialapigateway.accountservice.service.AccountService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

// Called by the other services, which have no logged-in user, so there is no ownership check.
// The gateway doesn't route /internal, so clients can't reach this through it.
@Slf4j
@RestController
@RequestMapping("/internal/v1/accounts")
public class InternalAccountController {

    private final AccountService accountService;

    @Autowired
    public InternalAccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @GetMapping
    public ResponseEntity<AccountResponse> getAccountByAccountNumber(@RequestParam String accountNumber) {
        log.debug("Received internal get account by account number request");
        return ResponseEntity.ok(this.accountService.getAccountByAccountNumber(accountNumber));
    }
}
