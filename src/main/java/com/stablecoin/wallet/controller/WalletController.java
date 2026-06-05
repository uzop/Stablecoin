package com.stablecoin.wallet.controller;

import com.stablecoin.wallet.dto.*;
import com.stablecoin.wallet.model.Currency;
import com.stablecoin.wallet.model.LedgerEntry;
import com.stablecoin.wallet.model.WalletTransaction;
import com.stablecoin.wallet.service.WalletService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
@Slf4j
public class WalletController {

    private final WalletService walletService;

    //DEPOSIT
    @PostMapping("/deposit")
    public ResponseEntity<WalletTransaction> deposit(@Valid @RequestBody DepositRequest request) {
        log.info("Received deposit request for user: {} | Amount: {} {}",
                request.getUserId(), request.getAmount(), request.getCurrency());
        WalletTransaction transaction = walletService.deposit(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(transaction);
    }

    //WITHDRAWAL
    @PostMapping("/withdraw")
    public ResponseEntity<WalletTransaction> withdraw(@Valid @RequestBody WithdrawRequest request) {
        log.info("Received withdrawal request for user: {} | Amount: {} {}",
                request.getUserId(), request.getAmount(), request.getCurrency());
        WalletTransaction transaction = walletService.withdraw(request);
        return ResponseEntity.ok(transaction);
    }

    //CURRENCY CONVERSION
    @PostMapping("/convert")
    public ResponseEntity<WalletTransaction> convert(@Valid @RequestBody ConvertRequest request) {
        log.info("Received conversion request for user: {} | {} -> {} | Amount: {}",
                request.getUserId(), request.getFromCurrency(), request.getToCurrency(), request.getAmount());
        WalletTransaction transaction = walletService.convert(request);
        return ResponseEntity.ok(transaction);
    }

    //REVERSAL
    @PostMapping("/reverse")
    public ResponseEntity<WalletTransaction> reverse(@Valid @RequestBody ReverseRequest request) {
        log.info("Received reversal request for transaction: {}", request.getOriginalTransactionId());
        WalletTransaction reversal = walletService.reverse(request);
        return ResponseEntity.ok(reversal);
    }

    //BALANCE QUERIES
    @GetMapping("/balance/{userId}/{currency}")
    public ResponseEntity<BigDecimal> getBalance(
            @PathVariable String userId,
            @PathVariable Currency currency) {

        BigDecimal balance = walletService.getBalance(userId, currency);
        log.info("Balance query - User: {} | Currency: {} | Balance: {}", userId, currency, balance);
        return ResponseEntity.ok(balance);
    }

    @GetMapping("/balances/{userId}")
    public ResponseEntity<Map<Currency, BigDecimal>> getAllBalances(@PathVariable String userId) {
        Map<Currency, BigDecimal> balances = walletService.getAllBalances(userId);
        return ResponseEntity.ok(balances);
    }

    //REFUND
    @PostMapping("/refund")
    public ResponseEntity<WalletTransaction> refund(@Valid @RequestBody ReverseRequest request) {
        log.info("Received refund request for transaction: {}", request.getOriginalTransactionId());
        WalletTransaction refundTx = walletService.refund(request);
        return ResponseEntity.ok(refundTx);
    }

    //RECONCILIATION
    @PostMapping("/reconcile")
    public ResponseEntity<WalletTransaction> reconcile(@RequestBody ReconciliationRequest request) {
        log.info("Received reconciliation request for externalRef: {}", request.getExternalRef());
        WalletTransaction tx = walletService.reconcile(
                request.getExternalRef(),
                request.getCurrency(),
                request.getExpectedAmount(),
                request.getNotes()
        );
        return ResponseEntity.ok(tx);
    }

    //AUDIT TRAIL
    @GetMapping("/audit/{userId}")
    public ResponseEntity<List<LedgerEntry>> getAuditTrail(@PathVariable String userId) {
        List<LedgerEntry> auditTrail = walletService.getAuditTrail(userId);
        log.info("Audit trail requested for user: {} | Entries: {}", userId, auditTrail.size());
        return ResponseEntity.ok(auditTrail);
    }

    //HEALTH CHECK
    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("Wallet Service is running - " + Instant.now());
    }

}
