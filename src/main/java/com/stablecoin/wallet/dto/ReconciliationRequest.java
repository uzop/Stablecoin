package com.stablecoin.wallet.dto;

import com.stablecoin.wallet.model.Currency;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class ReconciliationRequest {

    @NotBlank
    private String externalRef;

    @NotNull
    private Currency currency;

    @NotNull
    private BigDecimal expectedAmount;

    private String notes;
}
