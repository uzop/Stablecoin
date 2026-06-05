package com.stablecoin.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ReverseRequest {
    @NotBlank
    private String originalTransactionId;

    private String reason;
}
