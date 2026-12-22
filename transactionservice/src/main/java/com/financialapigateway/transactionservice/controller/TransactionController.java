package com.financialapigateway.transactionservice.controller;

import com.financialapigateway.transactionservice.dto.CashTransactionDto;
import com.financialapigateway.transactionservice.dto.TransactionDto;
import com.financialapigateway.transactionservice.enumeration.Status;
import com.financialapigateway.transactionservice.response.TransactionResponse;
import com.financialapigateway.transactionservice.service.TransactionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/transactions")
public class TransactionController {

    private final TransactionService transactionService;

    @Autowired
    public TransactionController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    // X-User-Id is set by the gateway from the verified JWT
    @PostMapping
    public ResponseEntity<TransactionResponse> createTransaction(@RequestHeader("X-User-Id") UUID userId, @RequestBody TransactionDto input) {
        log.debug("Received create transaction request");
        return ResponseEntity.ok(this.transactionService.createTransaction(userId, input));
    }

    @PostMapping("/deposit")
    public ResponseEntity<TransactionResponse> deposit(@RequestHeader("X-User-Id") UUID userId, @RequestBody CashTransactionDto input) {
        log.debug("Received deposit request userId={}", userId);
        return ResponseEntity.ok(this.transactionService.deposit(userId, input));
    }

    @PostMapping("/withdraw")
    public ResponseEntity<TransactionResponse> withdraw(@RequestHeader("X-User-Id") UUID userId, @RequestBody CashTransactionDto input) {
        log.debug("Received withdraw request userId={}", userId);
        return ResponseEntity.ok(this.transactionService.withdraw(userId, input));
    }

    @GetMapping("/{transactionId}")
    public ResponseEntity<TransactionResponse> getTransactionByTransactionId(@RequestHeader("X-User-Id") UUID userId, @PathVariable("transactionId") UUID transactionId) {
        log.debug("Received get transaction request transactionId={}", transactionId);
        return ResponseEntity.ok(this.transactionService.getTransactionById(userId, transactionId));
    }

    @GetMapping()
    public ResponseEntity<List<TransactionResponse>> getAllTransactionsByAccountNumber(
            @RequestHeader("X-User-Id") UUID userId,
            @RequestParam(required = true) String accountNumber,
            @RequestParam(required = false) Status status
    ) {
        log.debug("Received get transactions by account number request status={}", status);
        return ResponseEntity.ok(this.transactionService.getAllTransactionsByAccountNumber(userId, accountNumber, status));
    }
}
