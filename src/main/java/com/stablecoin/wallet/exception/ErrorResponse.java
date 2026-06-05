package com.stablecoin.wallet.exception;

import lombok.Data;

import java.time.Instant;
import java.util.Map;

@Data
public class ErrorResponse {
    private final String code;
    private final String message;
    private final Instant timestamp;
    private Map<String, String> details;

    public ErrorResponse(String code, String message, Instant timestamp) {
        this.code = code;
        this.message = message;
        this.timestamp = timestamp;
    }
}
