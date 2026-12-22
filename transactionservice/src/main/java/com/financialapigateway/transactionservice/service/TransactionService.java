package com.financialapigateway.transactionservice.service;

import com.financialapigateway.transactionservice.dto.CashTransactionDto;
import com.financialapigateway.transactionservice.dto.TransactionDto;
import com.financialapigateway.transactionservice.entity.OutboxEvent;
import com.financialapigateway.transactionservice.entity.Transaction;
import com.financialapigateway.transactionservice.enumeration.Status;
import com.financialapigateway.transactionservice.enumeration.TransactionType;
import com.financialapigateway.transactionservice.event.TransactionResultEvent;
import com.financialapigateway.transactionservice.exceptions.AccountAccessDeniedException;
import com.financialapigateway.transactionservice.exceptions.AccountNotFoundException;
import com.financialapigateway.transactionservice.exceptions.InsufficientBalanceException;
import com.financialapigateway.transactionservice.exceptions.InvalidAmountException;
import com.financialapigateway.transactionservice.exceptions.TransactionNotFoundException;
import com.financialapigateway.transactionservice.feignclient.AccountClient;
import com.financialapigateway.transactionservice.repository.OutboxEventRepository;
import com.financialapigateway.transactionservice.repository.TransactionRepository;
import com.financialapigateway.transactionservice.response.AccountResponse;
import com.financialapigateway.transactionservice.response.TransactionResponse;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

@Slf4j
@Service
public class TransactionService {

    // Stands in for the other side of a deposit or withdrawal, where no second account is involved
    private static final String EXTERNAL = "EXTERNAL";

    private final TransactionRepository transactionRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final AccountClient accountClient;
    private final TransactionTemplate transactionTemplate;
    private final Executor accountLookupExecutor;
    private final BigDecimal minAmount;
    private final BigDecimal maxDeposit;
    private final BigDecimal maxWithdrawal;

    @Autowired
    public TransactionService(TransactionRepository transactionRepository, OutboxEventRepository outboxEventRepository, AccountClient accountClient,
                              TransactionTemplate transactionTemplate, @Qualifier("accountLookupExecutor") Executor accountLookupExecutor,
                              @Value("${general.limits.min-amount}") BigDecimal minAmount,
                              @Value("${general.limits.max-deposit}") BigDecimal maxDeposit,
                              @Value("${general.limits.max-withdrawal}") BigDecimal maxWithdrawal) {
        this.transactionRepository = transactionRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.accountClient = accountClient;
        this.transactionTemplate = transactionTemplate;
        this.accountLookupExecutor = accountLookupExecutor;
        this.minAmount = minAmount;
        this.maxDeposit = maxDeposit;
        this.maxWithdrawal = maxWithdrawal;
    }

    /**
     * Rejects amounts that are missing, zero or negative, have more than 2 decimal places,
     * or are too large for the NUMERIC(19,2) column.
     *
     * @param amount the requested amount
     */
    private void validateAmount(BigDecimal amount) {
        if (amount == null) {
            log.warn("Rejected new transaction: amount is missing");
            throw new InvalidAmountException("amount is required");
        }
        if (amount.signum() <= 0) {
            log.warn("Rejected new transaction: amount is not greater than 0");
            throw new InvalidAmountException("amount must be greater than 0");
        }
        // stripTrailingZeros so 50.10 or 50.100 count as 2 decimal places, but 0.005 doesn't
        if (amount.stripTrailingZeros().scale() > 2) {
            log.warn("Rejected new transaction: amount has more than 2 decimal places");
            throw new InvalidAmountException("amount must have at most 2 decimal places");
        }
        // digits before the decimal point must fit NUMERIC(19,2), which allows 17
        if (amount.precision() - amount.scale() > 17) {
            log.warn("Rejected new transaction: amount is too large");
            throw new InvalidAmountException("amount is too large");
        }
    }

    /**
     * Validates and saves a new PENDING transaction.
     * <p>
     * The transaction and its outbox row are saved in one DB transaction, and OutboxRelay sends the
     * event to Kafka. The account lookups run before that DB transaction starts, so no DB connection
     * is held while waiting on the Account Service.
     *
     * @param userId the logged-in user, who must own the sender account
     * @param input
     * @return the saved transaction, still PENDING
     */
    public TransactionResponse createTransaction(UUID userId, TransactionDto input) {
        log.debug("Creating transaction userId={}", userId);
        validateAmount(input.getAmount());
        AccountResponse sender;
        AccountResponse receiver;
        // Recipient lookup runs on another thread while this thread looks up the sender
        CompletableFuture<AccountResponse> receiverLookup = CompletableFuture.supplyAsync(
                () -> this.accountClient.getAccountByAccountNumber(input.getRecipientId()), this.accountLookupExecutor);
        try {
            sender = this.accountClient.getAccountByAccountNumber(input.getSenderId());
            receiver = joinLookup(receiverLookup);
        } catch (FeignException.NotFound ex) {
            log.warn("Sender or recipient account not found for new transaction");
            throw new AccountNotFoundException("Account not found");
        }
        checkOwner(userId, sender);
        if (sender.getBalance().compareTo(input.getAmount()) < 0) {
            log.warn("Insufficient balance for new transaction senderAccountId={}", sender.getAccountId());
            throw new InsufficientBalanceException("Sender account balance is insufficient");
        }

        return savePendingTransaction(TransactionType.TRANSFER, input.getSenderId(), input.getRecipientId(), input.getAmount());
    }

    /**
     * Validates and saves a new PENDING deposit. The Account Service adds the money later.
     *
     * @param userId the logged-in user, who must own the account
     * @param input
     * @return the saved transaction, still PENDING
     */
    public TransactionResponse deposit(UUID userId, CashTransactionDto input) {
        log.debug("Creating deposit userId={}", userId);
        validateAmount(input.getAmount());
        validateLimits(input.getAmount(), this.maxDeposit);
        getOwnedAccount(userId, input.getAccountNumber());

        return savePendingTransaction(TransactionType.DEPOSIT, EXTERNAL, input.getAccountNumber(), input.getAmount());
    }

    /**
     * Validates and saves a new PENDING withdrawal. The Account Service checks the balance again
     * when it takes the money out, since the balance can change before then.
     *
     * @param userId the logged-in user, who must own the account
     * @param input
     * @return the saved transaction, still PENDING
     */
    public TransactionResponse withdraw(UUID userId, CashTransactionDto input) {
        log.debug("Creating withdrawal userId={}", userId);
        validateAmount(input.getAmount());
        validateLimits(input.getAmount(), this.maxWithdrawal);
        AccountResponse account = getOwnedAccount(userId, input.getAccountNumber());
        if (account.getBalance().compareTo(input.getAmount()) < 0) {
            log.warn("Insufficient balance for new withdrawal accountId={}", account.getAccountId());
            throw new InsufficientBalanceException("Account balance is insufficient");
        }

        return savePendingTransaction(TransactionType.WITHDRAWAL, input.getAccountNumber(), EXTERNAL, input.getAmount());
    }

    private void validateLimits(BigDecimal amount, BigDecimal maxAmount) {
        if (amount.compareTo(this.minAmount) < 0) {
            log.warn("Rejected new transaction: amount is below the minimum");
            throw new InvalidAmountException("amount must be at least " + this.minAmount.toPlainString());
        }
        if (amount.compareTo(maxAmount) > 0) {
            log.warn("Rejected new transaction: amount is above the maximum");
            throw new InvalidAmountException("amount must be at most " + maxAmount.toPlainString());
        }
    }

    private AccountResponse getOwnedAccount(UUID userId, String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank()) {
            log.warn("Account number is missing userId={}", userId);
            throw new AccountNotFoundException("Account not found");
        }
        AccountResponse account;
        try {
            account = this.accountClient.getAccountByAccountNumber(accountNumber);
        } catch (FeignException.NotFound ex) {
            log.warn("Account not found userId={}", userId);
            throw new AccountNotFoundException("Account not found");
        }
        checkOwner(userId, account);
        return account;
    }

    private void checkOwner(UUID userId, AccountResponse account) {
        if (!userId.equals(account.getUserId())) {
            log.warn("Account not owned by user accountId={} userId={}", account.getAccountId(), userId);
            throw new AccountAccessDeniedException("You do not own this account");
        }
    }

    private boolean isOwner(UUID userId, String accountNumber) {
        // EXTERNAL isn't a real account, so nobody owns it
        if (EXTERNAL.equals(accountNumber)) {
            return false;
        }
        try {
            return userId.equals(this.accountClient.getAccountByAccountNumber(accountNumber).getUserId());
        } catch (FeignException.NotFound ex) {
            return false;
        }
    }

    // Saves the transaction and its outbox row in one DB transaction
    private TransactionResponse savePendingTransaction(TransactionType type, String senderId, String recipientId, BigDecimal amount) {
        Transaction transaction = new Transaction();
        transaction.setType(type);
        transaction.setSenderId(senderId);
        transaction.setRecipientId(recipientId);
        transaction.setAmount(amount);
        transaction.setStatus(Status.PENDING);
        transaction.setCreatedAt(LocalDateTime.now());

        this.transactionTemplate.executeWithoutResult(status -> {
            this.transactionRepository.save(transaction);
            this.outboxEventRepository.save(mapToOutboxEvent(transaction));
        });
        return mapToResponse(transaction);
    }

    /**
     * Gets a transaction, if the user owns the sender or recipient account.
     *
     * @param userId the logged-in user
     * @param transactionId
     * @return the transaction
     */
    public TransactionResponse getTransactionById(UUID userId, UUID transactionId) {
        log.debug("Getting transaction transactionId={}", transactionId);
        Transaction transaction = this.transactionRepository.findById(transactionId).orElseThrow(() -> {
            log.warn("Transaction not found transactionId={}", transactionId);
            return new TransactionNotFoundException("Transaction not found");
        });
        if (!isOwner(userId, transaction.getSenderId()) && !isOwner(userId, transaction.getRecipientId())) {
            log.warn("Transaction access denied transactionId={} userId={}", transactionId, userId);
            throw new AccountAccessDeniedException("You are not part of this transaction");
        }
        return mapToResponse(transaction);
    }

    public List<TransactionResponse> getAllTransactionsByAccountNumber(UUID userId, String accountNumber, Status status) {
        log.debug("Getting transactions by account number status={}", status);
        getOwnedAccount(userId, accountNumber);
        List<Transaction> transactions;

        if (status == null) {
            transactions = this.transactionRepository.findBySenderIdOrRecipientId(accountNumber, accountNumber);
        } else {
            transactions = this.transactionRepository.findByAccountNumberAndStatus(accountNumber, status);
        }
        return transactions.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    /**
     * Counts the transfers an account sent after the given time. Withdrawals are not counted.
     * <p>
     * Used by the Fraud Service's frequency rule, so it gets one number instead of the full history.
     *
     * @param senderId account number of the sender
     * @param since only transfers created after this time are counted
     * @return number of matching transfers
     */
    public long countSentTransactionsSince(String senderId, LocalDateTime since) {
        log.debug("Counting sent transactions since={}", since);
        return this.transactionRepository.countBySenderIdAndTypeAndCreatedAtAfter(senderId, TransactionType.TRANSFER, since);
    }

    /**
     * Sets a PENDING transaction to its final status.
     * <p>
     * Ignores results for unknown or already-final transactions. Errors are left to the Kafka
     * error handler, which retries and then sends the record to the DLT.
     *
     * @param transactionResultEvent
     */
    public void updateTransactionStatus(TransactionResultEvent transactionResultEvent) {
        log.debug("Updating transaction status transactionId={} status={}", transactionResultEvent.getTransactionId(), transactionResultEvent.getStatus());
        Optional<Transaction> transactionOptional = this.transactionRepository.findById(transactionResultEvent.getTransactionId());
        if (transactionOptional.isPresent()) {
            Transaction transaction = transactionOptional.get();
            // Only PENDING can move to a final state, so a late or duplicate result can't overwrite it
            if (transaction.getStatus() != Status.PENDING) {
                log.warn("Ignoring status update for finalized transactionId={} {} -> {}", transactionResultEvent.getTransactionId(), transaction.getStatus(), transactionResultEvent.getStatus());
                return;
            }
            transaction.setStatus(transactionResultEvent.getStatus());
            this.transactionRepository.save(transaction);
            log.info("Transaction updated transactionId={} status={}", transactionResultEvent.getTransactionId(), transactionResultEvent.getStatus());
        } else {
            log.warn("Transaction not found for status update transactionId={}", transactionResultEvent.getTransactionId());
        }
    }

    // Waits for an async lookup and rethrows its original exception (e.g. FeignException.NotFound)
    private AccountResponse joinLookup(CompletableFuture<AccountResponse> lookup) {
        try {
            return lookup.join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw ex;
        }
    }

    private TransactionResponse mapToResponse(Transaction transaction) {
        TransactionResponse response = new TransactionResponse();
        response.setTransactionId(transaction.getTransactionId());
        response.setStatus(transaction.getStatus());
        response.setAmount(transaction.getAmount());
        response.setSender(transaction.getSenderId());
        response.setRecipient(transaction.getRecipientId());
        response.setCreationDate(transaction.getCreatedAt());
        response.setType(transaction.getType());
        return response;
    }

    private OutboxEvent mapToOutboxEvent(Transaction input) {
        OutboxEvent outboxEvent = new OutboxEvent();
        outboxEvent.setTransactionId(input.getTransactionId());
        outboxEvent.setAmount(input.getAmount());
        outboxEvent.setSenderId(input.getSenderId());
        outboxEvent.setRecipientId(input.getRecipientId());
        outboxEvent.setCreatedAt(input.getCreatedAt());
        outboxEvent.setStatus(input.getStatus());
        outboxEvent.setType(input.getType());
        return outboxEvent;
    }
}
