package com.financialapigateway.accountservice.event;

import com.financialapigateway.accountservice.enumeration.Status;
import com.financialapigateway.accountservice.enumeration.TransactionType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TransactionEvent {
    private UUID transactionId;
    private String senderId;
    private String recipientId;
    private BigDecimal amount;
    private Status status;
    private LocalDateTime createdAt;
    private TransactionType type = TransactionType.TRANSFER;
}
