package com.financialapigateway.transactionservice.entity;

import com.financialapigateway.transactionservice.enumeration.Status;
import com.financialapigateway.transactionservice.enumeration.TransactionType;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Data
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "transactions", indexes = {
        @Index(name = "idx_transactions_sender_id", columnList = "senderId"),
        @Index(name = "idx_transactions_recipient_id", columnList = "recipientId"),
        @Index(name = "idx_transactions_sender_id_created_at", columnList = "senderId, createdAt")
})
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID transactionId;

    // Account number in the Account Service, or EXTERNAL for the outside of a deposit or withdrawal
    @Column(nullable = false)
    private String senderId;
    @Column(nullable = false)
    private String recipientId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private Status status;
    @Column(nullable = false)
    private LocalDateTime createdAt;
    // The default fills in rows saved before this column existed, which are all transfers
    @Column(nullable = false)
    @ColumnDefault("'TRANSFER'")
    @Enumerated(EnumType.STRING)
    private TransactionType type;
}
