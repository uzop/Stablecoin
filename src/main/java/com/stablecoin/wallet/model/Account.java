package com.stablecoin.wallet.model;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Entity
@Table(name = "accounts")
@Getter
@Setter
public class Account {
    @EmbeddedId
    private AccountId id;
    private BigDecimal balance = BigDecimal.ZERO;
}
