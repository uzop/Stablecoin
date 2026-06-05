package com.stablecoin.wallet.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "accounts")
@Getter
@Setter
public class Account {

    @EmbeddedId
    private AccountId id;

    @Column(precision = 20, scale = 8)
    private BigDecimal ledgerBalance = BigDecimal.ZERO;

    @Column(precision = 20, scale = 8)
    private BigDecimal availableBalance = BigDecimal.ZERO;

    @Column(precision = 20, scale = 8)
    private BigDecimal lockedBalance = BigDecimal.ZERO;

    private Instant updatedAt = Instant.now();
}
