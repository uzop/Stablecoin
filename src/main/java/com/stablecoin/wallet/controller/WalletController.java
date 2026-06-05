package com.stablecoin.wallet.controller;

import com.stablecoin.wallet.dto.*;
import com.stablecoin.wallet.model.Account;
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

    //REFUND
    @PostMapping("/refund")
    public ResponseEntity<WalletTransaction> refund(@Valid @RequestBody ReverseRequest request) {
        log.info("Received refund request for transaction: {}", request.getOriginalTransactionId());
        WalletTransaction tx = walletService.refund(request);
        return ResponseEntity.ok(tx);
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

    @GetMapping("/balance/available/{userId}/{currency}")
    public ResponseEntity<BigDecimal> getAvailableBalance(
            @PathVariable String userId, @PathVariable Currency currency) {
        return ResponseEntity.ok(walletService.getAvailableBalance(userId, currency));
    }

    @GetMapping("/balance/ledger/{userId}/{currency}")
    public ResponseEntity<BigDecimal> getLedgerBalance(
            @PathVariable String userId, @PathVariable Currency currency) {
        return ResponseEntity.ok(walletService.getLedgerBalance(userId, currency));
    }

    @GetMapping("/account/{userId}/{currency}")
    public ResponseEntity<Account> getAccountDetails(
            @PathVariable String userId, @PathVariable Currency currency) {
        return ResponseEntity.ok(walletService.getAccount(userId, currency));
    }

    @GetMapping("/balances/available/{userId}")
    public ResponseEntity<Map<Currency, BigDecimal>> getAllAvailableBalances(@PathVariable String userId) {
        Map<Currency, BigDecimal> balances = walletService.getAllAvailableBalances(userId);
        return ResponseEntity.ok(balances);
    }

}