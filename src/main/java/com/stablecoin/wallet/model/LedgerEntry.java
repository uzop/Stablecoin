package com.stablecoin.wallet.model;

import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ledger_entries")
@Data
public class LedgerEntry {
    @Id
    private String entryId = UUID.randomUUID().toString();
    private String transactionId;
    @Embedded
    private AccountId accountId;
    private BigDecimal amount;
    private String description;
    private Instant timestamp = Instant.now();
    private String externalRef;
}
