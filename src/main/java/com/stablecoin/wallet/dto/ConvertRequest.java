package com.stablecoin.wallet.dto;

import com.stablecoin.wallet.model.Currency;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class ConvertRequest {
    @NotNull
    private String userId;

    @NotNull
    private Currency fromCurrency;

    @NotNull
    private Currency toCurrency;

    @NotNull
    @DecimalMin(value = "0.01")
    private BigDecimal amount;

    @NotNull
    @DecimalMin(value = "0.000001")
    private BigDecimal rate;
}
