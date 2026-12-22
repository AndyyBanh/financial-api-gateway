package com.financialapigateway.transactionservice.controller;

import com.financialapigateway.transactionservice.service.TransactionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

// Called by the Fraud Service, which has no logged-in user, so there is no ownership check.
// The gateway doesn't route /internal, so clients can't reach this through it.
@Slf4j
@RestController
@RequestMapping("/internal/v1/transactions")
public class InternalTransactionController {

    private final TransactionService transactionService;

    @Autowired
    public InternalTransactionController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    @GetMapping("/count")
    public ResponseEntity<Long> countSentTransactionsSince(
            @RequestParam(required = true) String senderId,
            @RequestParam(required = true) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime since
    ) {
        log.debug("Received count sent transactions request since={}", since);
        return ResponseEntity.ok(this.transactionService.countSentTransactionsSince(senderId, since));
    }
}
