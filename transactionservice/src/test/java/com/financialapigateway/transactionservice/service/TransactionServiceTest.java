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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class TransactionServiceTest {

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private AccountClient accountClient;

    private TransactionService transactionService;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Same-thread executor so the async recipient lookup runs inline in tests
        this.transactionService = new TransactionService(this.transactionRepository, this.outboxEventRepository, this.accountClient,
                new TransactionTemplate(this.transactionManager), Runnable::run,
                new BigDecimal("1.00"), new BigDecimal("10000.00"), new BigDecimal("2500.00"));
    }

    @Test
    void shouldThrowAccountNotFoundExceptionWhenAccountNotFound() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50"));

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId()))
                .thenThrow(FeignException.NotFound.class);
        // Both lookups now start together, so the recipient is looked up too
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId())).thenReturn(new AccountResponse());

        assertThrows(AccountNotFoundException.class, () -> this.transactionService.createTransaction(this.userId, input));

        verify(this.transactionRepository, never()).save(any());
    }

    @Test
    void shouldThrowInsufficientBalanceException() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50"));

        AccountResponse sender = new AccountResponse();
        sender.setUserId(this.userId);
        sender.setAccountNumber(input.getSenderId());
        sender.setBalance(new BigDecimal("0"));
        AccountResponse recipient = new AccountResponse();
        recipient.setAccountNumber(input.getRecipientId());

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId())).thenReturn(sender);
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId())).thenReturn(recipient);

        assertThrows(InsufficientBalanceException.class,
                () -> this.transactionService.createTransaction(this.userId, input));

        verify(this.transactionRepository, never()).save(any());
    }

    @Test
    void shouldCreateTransaction() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50"));

        AccountResponse sender = new AccountResponse();
        sender.setUserId(this.userId);
        sender.setAccountNumber(input.getSenderId());
        sender.setBalance(new BigDecimal("100"));
        AccountResponse recipient = new AccountResponse();
        recipient.setAccountNumber(input.getRecipientId());
        recipient.setBalance(new BigDecimal("0"));

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId())).thenReturn(sender);
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId())).thenReturn(recipient);

        this.transactionService.createTransaction(this.userId, input);

        verify(this.transactionRepository).save(pendingTransactionFor(input));
        verify(this.outboxEventRepository).save(pendingOutboxEventFor(input));
    }
    
    @Test
    void shouldSaveTransactionAndOutboxEventInOneDbTransactionAfterLookups() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50"));

        AccountResponse sender = new AccountResponse();
        sender.setUserId(this.userId);
        sender.setAccountNumber(input.getSenderId());
        sender.setBalance(new BigDecimal("100"));
        AccountResponse recipient = new AccountResponse();
        recipient.setAccountNumber(input.getRecipientId());
        recipient.setBalance(new BigDecimal("0"));

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId())).thenReturn(sender);
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId())).thenReturn(recipient);

        this.transactionService.createTransaction(this.userId, input);

        InOrder inOrder = inOrder(this.accountClient, this.transactionManager, this.transactionRepository, this.outboxEventRepository);
        inOrder.verify(this.accountClient).getAccountByAccountNumber(input.getSenderId());
        inOrder.verify(this.transactionManager).getTransaction(any());
        inOrder.verify(this.transactionRepository).save(pendingTransactionFor(input));
        inOrder.verify(this.outboxEventRepository).save(pendingOutboxEventFor(input));
        inOrder.verify(this.transactionManager).commit(any());
    }

    @Test
    void shouldRejectNegativeAmount() {
        assertAmountRejected(new BigDecimal("-50"), "amount must be greater than 0");
    }

    @Test
    void shouldRejectZeroAmount() {
        assertAmountRejected(new BigDecimal("0"), "amount must be greater than 0");
    }

    @Test
    void shouldRejectMissingAmount() {
        assertAmountRejected(null, "amount is required");
    }

    @Test
    void shouldRejectMoreThanTwoDecimalPlaces() {
        assertAmountRejected(new BigDecimal("0.005"), "amount must have at most 2 decimal places");
    }

    @Test
    void shouldRejectAmountTooLarge() {
        assertAmountRejected(new BigDecimal("123456789012345678"), "amount is too large");
    }

    @Test
    void shouldAcceptAmountWithTrailingZero() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50.10"));

        AccountResponse sender = new AccountResponse();
        sender.setUserId(this.userId);
        sender.setAccountNumber(input.getSenderId());
        sender.setBalance(new BigDecimal("100"));
        AccountResponse recipient = new AccountResponse();
        recipient.setAccountNumber(input.getRecipientId());
        recipient.setBalance(new BigDecimal("0"));

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId())).thenReturn(sender);
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId())).thenReturn(recipient);

        this.transactionService.createTransaction(this.userId, input);

        verify(this.transactionRepository).save(pendingTransactionFor(input));
        verify(this.outboxEventRepository).save(pendingOutboxEventFor(input));
    }

    @Test
    void shouldNotUpdateTransaction() {
        TransactionResultEvent event = new TransactionResultEvent();
        event.setTransactionId(UUID.randomUUID());
        event.setStatus(Status.COMPLETE);

        when(this.transactionRepository.findById(event.getTransactionId())).thenReturn(Optional.empty());

        this.transactionService.updateTransactionStatus(event);

        verify(this.transactionRepository, never()).save(any());
    }

    @Test
    void shouldUpdateTransaction() {
        TransactionResultEvent event = new TransactionResultEvent();
        event.setTransactionId(UUID.randomUUID());
        event.setStatus(Status.COMPLETE);

        Optional<Transaction> transactionOptional = Optional.of(new Transaction());
        when(this.transactionRepository.findById(event.getTransactionId())).thenReturn(transactionOptional);

        Transaction transaction = transactionOptional.get();
        transaction.setTransactionId(event.getTransactionId());
        transaction.setStatus(Status.PENDING);

        this.transactionService.updateTransactionStatus(event);

        verify(this.transactionRepository).save(transactionWith(event.getTransactionId(), Status.COMPLETE));
    }

    @Test
    void shouldNotOverwriteFinalizedTransaction() {
        TransactionResultEvent event = new TransactionResultEvent();
        event.setTransactionId(UUID.randomUUID());
        event.setStatus(Status.FAILED);

        Transaction transaction = new Transaction();
        transaction.setTransactionId(event.getTransactionId());
        transaction.setStatus(Status.COMPLETE);
        when(this.transactionRepository.findById(event.getTransactionId())).thenReturn(Optional.of(transaction));

        this.transactionService.updateTransactionStatus(event);

        assertEquals(Status.COMPLETE, transaction.getStatus());
        verify(this.transactionRepository, never()).save(any());
    }

    @Test
    void shouldThrowAccountNotFoundExceptionWhenRecipientNotFound() {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(new BigDecimal("50"));

        when(this.accountClient.getAccountByAccountNumber(input.getSenderId())).thenReturn(new AccountResponse());
        when(this.accountClient.getAccountByAccountNumber(input.getRecipientId()))
                .thenThrow(FeignException.NotFound.class);

        assertThrows(AccountNotFoundException.class, () -> this.transactionService.createTransaction(this.userId, input));

        verify(this.transactionRepository, never()).save(any());
    }

    @Test
    void shouldCountSentTransactionsSince() {
        LocalDateTime since = LocalDateTime.now().minusMinutes(10);
        when(this.transactionRepository.countBySenderIdAndTypeAndCreatedAtAfter("123", TransactionType.TRANSFER, since)).thenReturn(7L);

        assertEquals(7L, this.transactionService.countSentTransactionsSince("123", since));
    }

    private void assertAmountRejected(BigDecimal amount, String expectedMessage) {
        TransactionDto input = new TransactionDto();
        input.setSenderId("123");
        input.setRecipientId("321");
        input.setAmount(amount);

        InvalidAmountException ex = assertThrows(InvalidAmountException.class,
                () -> this.transactionService.createTransaction(this.userId, input));

        assertEquals(expectedMessage, ex.getMessage());
        verifyNoInteractions(this.accountClient);
        verify(this.transactionRepository, never()).save(any());
        verify(this.outboxEventRepository, never()).save(any());
    }

    private static Transaction pendingTransactionFor(TransactionDto input) {
        return argThat(transaction -> transaction.getSenderId().equals(input.getSenderId())
                && transaction.getRecipientId().equals(input.getRecipientId())
                && transaction.getAmount().compareTo(input.getAmount()) == 0
                && transaction.getType() == TransactionType.TRANSFER
                && transaction.getStatus() == Status.PENDING);
    }

    private static OutboxEvent pendingOutboxEventFor(TransactionDto input) {
        return argThat(outboxEvent -> outboxEvent.getSenderId().equals(input.getSenderId())
                && outboxEvent.getRecipientId().equals(input.getRecipientId())
                && outboxEvent.getAmount().compareTo(input.getAmount()) == 0
                && outboxEvent.getType() == TransactionType.TRANSFER
                && outboxEvent.getStatus() == Status.PENDING);
    }

    private static Transaction transactionWith(UUID transactionId, Status status) {
        return argThat(transaction -> transaction.getTransactionId().equals(transactionId) && transaction.getStatus() == status);
    }

    @Test
    void shouldCreateDeposit() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("0"));

        TransactionResponse response = this.transactionService.deposit(this.userId, cashInput("50"));

        assertEquals(TransactionType.DEPOSIT, response.getType());
        assertEquals(Status.PENDING, response.getStatus());
        verify(this.transactionRepository).save(transactionOf(TransactionType.DEPOSIT, "EXTERNAL", "123", "50"));
        verify(this.outboxEventRepository).save(outboxEventOf(TransactionType.DEPOSIT, "EXTERNAL", "123", "50"));
    }

    @Test
    void shouldCreateWithdrawal() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("100"));

        TransactionResponse response = this.transactionService.withdraw(this.userId, cashInput("50"));

        assertEquals(TransactionType.WITHDRAWAL, response.getType());
        assertEquals(Status.PENDING, response.getStatus());
        verify(this.transactionRepository).save(transactionOf(TransactionType.WITHDRAWAL, "123", "EXTERNAL", "50"));
        verify(this.outboxEventRepository).save(outboxEventOf(TransactionType.WITHDRAWAL, "123", "EXTERNAL", "50"));
    }

    @Test
    void shouldAllowWithdrawingFullBalance() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("50.00"));

        this.transactionService.withdraw(this.userId, cashInput("50"));

        verify(this.transactionRepository).save(transactionOf(TransactionType.WITHDRAWAL, "123", "EXTERNAL", "50"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "10000"})
    void shouldAllowDepositAtLimits(String amount) {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("0"));

        this.transactionService.deposit(this.userId, cashInput(amount));

        verify(this.transactionRepository).save(transactionOf(TransactionType.DEPOSIT, "EXTERNAL", "123", amount));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2500"})
    void shouldAllowWithdrawalAtLimits(String amount) {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("5000"));

        this.transactionService.withdraw(this.userId, cashInput(amount));

        verify(this.transactionRepository).save(transactionOf(TransactionType.WITHDRAWAL, "123", "EXTERNAL", amount));
    }

    @ParameterizedTest
    @CsvSource({"0.99, amount must be at least 1.00", "10000.01, amount must be at most 10000.00", "-5, amount must be greater than 0"})
    void shouldRejectDepositOutsideLimits(String amount, String expectedMessage) {
        InvalidAmountException ex = assertThrows(InvalidAmountException.class,
                () -> this.transactionService.deposit(this.userId, cashInput(amount)));

        assertEquals(expectedMessage, ex.getMessage());
        verifyNoInteractions(this.accountClient);
        verifyNothingSaved();
    }

    @ParameterizedTest
    @CsvSource({"0.99, amount must be at least 1.00", "2500.01, amount must be at most 2500.00", "-5, amount must be greater than 0"})
    void shouldRejectWithdrawalOutsideLimits(String amount, String expectedMessage) {
        InvalidAmountException ex = assertThrows(InvalidAmountException.class,
                () -> this.transactionService.withdraw(this.userId, cashInput(amount)));

        assertEquals(expectedMessage, ex.getMessage());
        verifyNoInteractions(this.accountClient);
        verifyNothingSaved();
    }

    @Test
    void shouldRejectCashTransactionWhenAccountNotFound() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenThrow(FeignException.NotFound.class);

        assertThrows(AccountNotFoundException.class, () -> this.transactionService.deposit(this.userId, cashInput("50")));
        assertThrows(AccountNotFoundException.class, () -> this.transactionService.withdraw(this.userId, cashInput("50")));

        verifyNothingSaved();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void shouldRejectCashTransactionWhenAccountNumberIsMissing(String accountNumber) {
        CashTransactionDto input = new CashTransactionDto(accountNumber, new BigDecimal("50"));

        assertThrows(AccountNotFoundException.class, () -> this.transactionService.deposit(this.userId, input));

        verifyNoInteractions(this.accountClient);
        verifyNothingSaved();
    }

    @Test
    void shouldRejectCashTransactionWhenUserDoesNotOwnAccount() {
        UUID otherUserId = UUID.randomUUID();
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("0"));

        assertThrows(AccountAccessDeniedException.class, () -> this.transactionService.deposit(otherUserId, cashInput("50")));
        assertThrows(AccountAccessDeniedException.class, () -> this.transactionService.withdraw(otherUserId, cashInput("50")));

        verifyNothingSaved();
    }

    @Test
    void shouldRejectWithdrawalWhenBalanceIsInsufficient() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("49.99"));

        assertThrows(InsufficientBalanceException.class, () -> this.transactionService.withdraw(this.userId, cashInput("50")));

        verifyNothingSaved();
    }

    @Test
    void shouldRejectTransferWhenUserDoesNotOwnSenderAccount() {
        TransactionDto input = new TransactionDto("123", "321", new BigDecimal("50"));
        AccountResponse sender = accountOwnedBy(UUID.randomUUID());
        sender.setBalance(BigDecimal.ZERO);
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(sender);
        when(this.accountClient.getAccountByAccountNumber("321")).thenReturn(accountOwnedBy(this.userId));

        assertThrows(AccountAccessDeniedException.class, () -> this.transactionService.createTransaction(this.userId, input));

        verifyNothingSaved();
    }

    @Test
    void shouldTransferToAccountOwnedByAnotherUser() {
        TransactionDto input = new TransactionDto("123", "321", new BigDecimal("50"));
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(ownedAccount("100"));
        when(this.accountClient.getAccountByAccountNumber("321")).thenReturn(accountOwnedBy(UUID.randomUUID()));

        this.transactionService.createTransaction(this.userId, input);

        verify(this.transactionRepository).save(pendingTransactionFor(input));
    }

    @Test
    void shouldGetTransactionAsSender() {
        Transaction transaction = savedTransaction("123", "321");
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(this.userId));

        assertEquals(transaction.getTransactionId(),
                this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()).getTransactionId());
    }

    @Test
    void shouldGetTransactionAsRecipient() {
        Transaction transaction = savedTransaction("321", "123");
        when(this.accountClient.getAccountByAccountNumber("321")).thenReturn(accountOwnedBy(UUID.randomUUID()));
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(this.userId));

        assertEquals(transaction.getTransactionId(),
                this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()).getTransactionId());
    }

    @Test
    void shouldGetOwnDeposit() {
        Transaction transaction = savedTransaction("EXTERNAL", "123");
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(this.userId));

        assertEquals(transaction.getTransactionId(),
                this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()).getTransactionId());
        verify(this.accountClient, never()).getAccountByAccountNumber("EXTERNAL");
    }

    @Test
    void shouldGetOwnWithdrawal() {
        Transaction transaction = savedTransaction("123", "EXTERNAL");
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(this.userId));

        assertEquals(transaction.getTransactionId(),
                this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()).getTransactionId());
    }

    @Test
    void shouldDenyTransactionWhenUserIsNotPartOfIt() {
        Transaction transaction = savedTransaction("123", "321");
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(UUID.randomUUID()));
        when(this.accountClient.getAccountByAccountNumber("321")).thenReturn(accountOwnedBy(UUID.randomUUID()));

        assertThrows(AccountAccessDeniedException.class,
                () -> this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()));
    }

    @Test
    void shouldDenyWithdrawalOfAnotherUser() {
        Transaction transaction = savedTransaction("123", "EXTERNAL");
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(UUID.randomUUID()));

        assertThrows(AccountAccessDeniedException.class,
                () -> this.transactionService.getTransactionById(this.userId, transaction.getTransactionId()));
        verify(this.accountClient, never()).getAccountByAccountNumber("EXTERNAL");
    }

    @Test
    void shouldThrowWhenTransactionNotFound() {
        UUID transactionId = UUID.randomUUID();
        when(this.transactionRepository.findById(transactionId)).thenReturn(Optional.empty());

        assertThrows(TransactionNotFoundException.class,
                () -> this.transactionService.getTransactionById(this.userId, transactionId));
        verifyNoInteractions(this.accountClient);
    }

    @Test
    void shouldListTransactionsOfOwnAccount() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(this.userId));
        when(this.transactionRepository.findBySenderIdOrRecipientId("123", "123")).thenReturn(List.of(new Transaction()));

        assertEquals(1, this.transactionService.getAllTransactionsByAccountNumber(this.userId, "123", null).size());
    }

    @Test
    void shouldDenyListingTransactionsOfAnotherUser() {
        when(this.accountClient.getAccountByAccountNumber("123")).thenReturn(accountOwnedBy(UUID.randomUUID()));

        assertThrows(AccountAccessDeniedException.class,
                () -> this.transactionService.getAllTransactionsByAccountNumber(this.userId, "123", null));
        verifyNoInteractions(this.transactionRepository);
    }

    private Transaction savedTransaction(String senderId, String recipientId) {
        Transaction transaction = new Transaction();
        transaction.setTransactionId(UUID.randomUUID());
        transaction.setSenderId(senderId);
        transaction.setRecipientId(recipientId);
        when(this.transactionRepository.findById(transaction.getTransactionId())).thenReturn(Optional.of(transaction));
        return transaction;
    }

    private static AccountResponse accountOwnedBy(UUID userId) {
        AccountResponse account = new AccountResponse();
        account.setUserId(userId);
        return account;
    }

    private void verifyNothingSaved() {
        verify(this.transactionRepository, never()).save(any());
        verify(this.outboxEventRepository, never()).save(any());
    }

    private AccountResponse ownedAccount(String balance) {
        AccountResponse account = new AccountResponse();
        account.setUserId(this.userId);
        account.setAccountNumber("123");
        account.setBalance(new BigDecimal(balance));
        return account;
    }

    private static CashTransactionDto cashInput(String amount) {
        return new CashTransactionDto("123", new BigDecimal(amount));
    }

    private static Transaction transactionOf(TransactionType type, String senderId, String recipientId, String amount) {
        return argThat(transaction -> transaction.getType() == type
                && transaction.getSenderId().equals(senderId)
                && transaction.getRecipientId().equals(recipientId)
                && transaction.getAmount().compareTo(new BigDecimal(amount)) == 0
                && transaction.getStatus() == Status.PENDING);
    }

    private static OutboxEvent outboxEventOf(TransactionType type, String senderId, String recipientId, String amount) {
        return argThat(outboxEvent -> outboxEvent.getType() == type
                && outboxEvent.getSenderId().equals(senderId)
                && outboxEvent.getRecipientId().equals(recipientId)
                && outboxEvent.getAmount().compareTo(new BigDecimal(amount)) == 0
                && outboxEvent.getStatus() == Status.PENDING);
    }
}
