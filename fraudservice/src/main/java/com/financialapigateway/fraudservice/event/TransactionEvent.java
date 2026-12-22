package com.financialapigateway.fraudservice.event;

import com.financialapigateway.fraudservice.enumeration.Status;
import com.financialapigateway.fraudservice.enumeration.TransactionType;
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
    // Events sent before this field existed are all transfers
    private TransactionType type = TransactionType.TRANSFER;
}
