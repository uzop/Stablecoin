package com.stablecoin.wallet.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transactions")
@Getter
@Setter
public class WalletTransaction {
    @Id
    private String id = UUID.randomUUID().toString();
    private String userId;
    private TransactionType type;
    private String sourceCurrency;
    private String targetCurrency;
    private BigDecimal amount;
    private BigDecimal rate;
    private TransactionStatus status = TransactionStatus.PENDING;
    private Instant createdAt = Instant.now();
    private String externalReference;
    private String reversalOf;
}
