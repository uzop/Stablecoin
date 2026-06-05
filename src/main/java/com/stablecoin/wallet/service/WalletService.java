package com.stablecoin.wallet.service;

import com.stablecoin.wallet.dto.ConvertRequest;
import com.stablecoin.wallet.dto.DepositRequest;
import com.stablecoin.wallet.dto.ReverseRequest;
import com.stablecoin.wallet.dto.WithdrawRequest;
import com.stablecoin.wallet.model.*;
import com.stablecoin.wallet.repository.*;
import com.stablecoin.wallet.util.JsonUtils;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class WalletService {

    private final LedgerRepository ledgerRepo;
    private final TransactionRepository txRepo;
    private final OutboxRepository outboxRepo;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final RateLimiterRegistry rateLimiterRegistry;
    private final UserRepository userRepository;
    private final AccountRepository accountRepo;

    //DEPOSIT

    @Transactional
    public WalletTransaction deposit(DepositRequest req) {
        checkRateLimitAndKyc(req.getUserId());
        if (txRepo.existsByExternalReference(req.getExternalRef())) {
            log.info("Idempotent deposit detected for ref: {}", req.getExternalRef());
            return txRepo.findByExternalReference(req.getExternalRef()).orElseThrow();
        }

        String txId = UUID.randomUUID().toString();

        // Double-entry accounting
        createLedgerEntry(txId, req.getUserId(), req.getCurrency(), req.getAmount(),
                "Deposit", req.getExternalRef());   // Credit user

        createLedgerEntry(txId, "SYSTEM", req.getCurrency(), req.getAmount().negate(),
                "Deposit source", req.getExternalRef());    // Debit external

        WalletTransaction tx = createAndSaveTransaction(txId, req.getUserId(),
                TransactionType.DEPOSIT, req.getCurrency(), req.getAmount(),
                null, req.getExternalRef(), null);

        publishOutboxEvent(txId, "TransactionCompleted", tx);
        log.info("Deposit completed: {} | Amount: {} {}", txId, req.getAmount(), req.getCurrency());
        return tx;
    }

    //WITHDRAWAL
    @Transactional
    public WalletTransaction withdraw(WithdrawRequest req) {
        if (txRepo.existsByExternalReference(req.getExternalRef())) {
            return txRepo.findByExternalReference(req.getExternalRef()).orElseThrow();
        }

        checkRateLimitAndKyc(req.getUserId());
        ledgerRepo.findForUpdate(req.getUserId(), req.getCurrency());

        BigDecimal available = getAvailableBalance(req.getUserId(), req.getCurrency());

        if (available.compareTo(req.getAmount()) < 0) {
            throw new IllegalStateException("Insufficient available balance for withdrawal");
        }

        String txId = UUID.randomUUID().toString();

        // Double-entry
        createLedgerEntry(txId, req.getUserId(), req.getCurrency(), req.getAmount().negate(),
                "Withdrawal", req.getExternalRef());   // Debit user

        createLedgerEntry(txId, "SYSTEM", req.getCurrency(), req.getAmount(),
                "Withdrawal destination", req.getExternalRef());   // Credit external

        WalletTransaction tx = createAndSaveTransaction(txId, req.getUserId(),
                TransactionType.WITHDRAWAL, req.getCurrency(), req.getAmount(),
                null, req.getExternalRef(), null);

        publishOutboxEvent(txId, "TransactionCompleted", tx);
        log.info("Withdrawal completed: {} | Amount: {} {}", txId, req.getAmount(), req.getCurrency());
        return tx;
    }

    //CURRENCY CONVERSION
    @Transactional
    public WalletTransaction convert(ConvertRequest req) {
        checkRateLimitAndKyc(req.getUserId());
        // Lock source currency account
        ledgerRepo.findForUpdate(req.getUserId(), req.getFromCurrency());

        BigDecimal available = getAvailableBalance(req.getUserId(), req.getFromCurrency());

        if (available.compareTo(req.getAmount()) < 0) {
            throw new IllegalStateException("Insufficient available balance for conversion");
        }

        BigDecimal toAmount = req.getAmount().multiply(req.getRate());
        String txId = UUID.randomUUID().toString();

        createLedgerEntry(txId, req.getUserId(), req.getFromCurrency(), req.getAmount().negate(),
                "Conversion out", null);

        createLedgerEntry(txId, req.getUserId(), req.getToCurrency(), toAmount,
                "Conversion in", null);

        WalletTransaction tx = createAndSaveTransaction(txId, req.getUserId(),
                TransactionType.CONVERSION, req.getFromCurrency(), req.getAmount(),
                req.getToCurrency(), null, null);
        tx.setRate(req.getRate());
        txRepo.save(tx);

        publishOutboxEvent(txId, "TransactionCompleted", tx);
        log.info("Conversion completed: {} | {} -> {}", txId, req.getFromCurrency(), req.getToCurrency());
        return tx;
    }

    //REVERSAL
    @Transactional
    public WalletTransaction reverse(ReverseRequest req) {
        checkRateLimitAndKyc(req.getUserId());

        WalletTransaction original = txRepo.findById(req.getOriginalTransactionId())
                .orElseThrow(() -> new IllegalArgumentException("Original transaction not found"));

        if (original.getStatus() == TransactionStatus.REVERSED) {
            throw new IllegalStateException("Transaction already reversed");
        }

        // Lock the affected accounts for safety
        ledgerRepo.findForUpdate(req.getUserId(), Currency.valueOf(original.getSourceCurrency()));

        String reversalTxId = UUID.randomUUID().toString();
        List<LedgerEntry> originalEntries = ledgerRepo.findByTransactionId(original.getId());

        for (LedgerEntry originalEntry : originalEntries) {
            createLedgerEntry(reversalTxId,
                    originalEntry.getAccountId().getUserId(),
                    originalEntry.getAccountId().getCurrency(),
                    originalEntry.getAmount().negate(),
                    "Reversal: " + (req.getReason() != null ? req.getReason() : "No reason"),
                    null);
        }

        WalletTransaction reversal = createAndSaveTransaction(reversalTxId, req.getUserId(),
                TransactionType.REVERSAL,
                Currency.valueOf(original.getSourceCurrency()),
                original.getAmount(),
                null, null, original.getId());

        reversal.setStatus(TransactionStatus.REVERSED);
        txRepo.save(reversal);

        original.setStatus(TransactionStatus.REVERSED);
        txRepo.save(original);

        publishOutboxEvent(reversalTxId, "TransactionReversed", reversal);
        log.info("Reversal completed for tx: {}", original.getId());
        return reversal;
    }

    //REFUND
    @Transactional
    public WalletTransaction refund(ReverseRequest req) {
        checkRateLimitAndKyc(req.getUserId());
        // Reuse reversal logic - Refund is essentially a reversal with different type
        WalletTransaction reversal = reverse(req);

        // Update type to REFUND for business clarity
        reversal.setType(TransactionType.REFUND);
        txRepo.save(reversal);

        log.info("Refund processed for original tx: {} | New tx: {}",
                req.getOriginalTransactionId(), reversal.getId());
        return reversal;
    }

    //FULL RECONCILIATION
    @Transactional
    public WalletTransaction reconcile(String externalRef, Currency currency,
                                       BigDecimal expectedAmount, String notes) {

        String txId = UUID.randomUUID().toString();

        // Calculate current ledger amount for this external reference
        BigDecimal ledgerTotal = ledgerRepo.findByExternalRef(externalRef).stream()
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal difference = expectedAmount.subtract(ledgerTotal);

        if (difference.compareTo(BigDecimal.ZERO) == 0) {
            log.info("Reconciliation successful - No difference for externalRef: {}", externalRef);
            // Still create a reconciliation record for audit
        } else {
            log.warn("Reconciliation mismatch detected for {} | Difference: {}", externalRef, difference);
        }

        // Create reconciliation adjustment entry (Double-entry)
        createLedgerEntry(txId, "RECONCILIATION", currency, difference,
                "Reconciliation adjustment: " + notes, externalRef);

        // Credit/Debit SYSTEM reconciliation account to keep ledger balanced
        createLedgerEntry(txId, "SYSTEM", currency, difference.negate(),
                "Reconciliation balancing", externalRef);

        WalletTransaction tx = createAndSaveTransaction(txId, "SYSTEM",
                TransactionType.RECONCILIATION, currency, difference,
                null, externalRef, null);

        publishOutboxEvent(txId, "ReconciliationCompleted", tx);

        log.info("Reconciliation completed for externalRef: {} | Difference: {}", externalRef, difference);
        return tx;
    }

    //HELPER METHODS
    private void createLedgerEntry(String txId, String userId, Currency currency,
                                   BigDecimal amount, String description, String externalRef) {

        // 1. Immutable audit entry (Source of Truth)
        LedgerEntry entry = new LedgerEntry();
        entry.setTransactionId(txId);
        entry.setAccountId(AccountId.of(userId, currency));
        entry.setAmount(amount);
        entry.setDescription(description);
        entry.setExternalRef(externalRef);
        ledgerRepo.save(entry);

        // 2. Update materialized balances (NEW - Available + Ledger)
        adjustMaterializedBalance(userId, currency, amount);
    }

    /**
     * Updates both ledger_balance and available_balance atomically
     */
    private void adjustMaterializedBalance(String userId, Currency currency, BigDecimal delta) {
        ledgerRepo.adjustBalance(userId, currency, delta);
    }

    private WalletTransaction createAndSaveTransaction(String id, String userId, TransactionType type,
                                                       Currency sourceCurrency, BigDecimal amount,
                                                       Currency targetCurrency, String externalRef,
                                                       String reversalOf) {
        WalletTransaction tx = new WalletTransaction();
        tx.setId(id);
        tx.setUserId(userId);
        tx.setType(type);
        tx.setSourceCurrency(sourceCurrency.name());
        tx.setTargetCurrency(targetCurrency != null ? targetCurrency.name() : null);
        tx.setAmount(amount);
        tx.setExternalReference(externalRef);
        tx.setReversalOf(reversalOf);
        tx.setStatus(TransactionStatus.COMPLETED);
        return txRepo.save(tx);
    }

    private void publishOutboxEvent(String aggregateId, String eventType, Object payload) {
        OutboxEvent event = new OutboxEvent();
        event.setAggregateType("WalletTransaction");
        event.setAggregateId(aggregateId);
        event.setEventType(eventType);
        event.setPayload(JsonUtils.toJson(payload));
        outboxRepo.save(event);
    }

    private void checkRateLimitAndKyc(String userId) {
        // Rate Limiting
        var rateLimiter = rateLimiterRegistry.rateLimiter("wallet-api");
        if (!rateLimiter.acquirePermission()) {
            throw new IllegalStateException("Rate limit exceeded. Please try again later.");
        }

        // KYC Check
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        if (!user.isKycCompleted()) {
            throw new IllegalStateException("KYC verification required before performing this transaction");
        }
    }


    /**
     * Returns AVAILABLE balance - what the user can actually spend right now
     */
    public BigDecimal getAvailableBalance(String userId, Currency currency) {
        Account account = accountRepo.findById(AccountId.of(userId, currency))
                .orElseGet(() -> createNewAccount(userId, currency));
        return account.getAvailableBalance();
    }

    /**
     * Returns LEDGER balance - immutable sum from ledger entries
     */
    public BigDecimal getLedgerBalance(String userId, Currency currency) {
        return ledgerRepo.sumAmountByAccountId(userId, currency);
    }

    /**
     * Returns full account with ledger, available and locked balances
     */
    public Account getAccount(String userId, Currency currency) {
        return accountRepo.findById(AccountId.of(userId, currency))
                .orElseGet(() -> createNewAccount(userId, currency));
    }

    private Account createNewAccount(String userId, Currency currency) {
        Account account = new Account();
        account.setId(AccountId.of(userId, currency));
        account.setLedgerBalance(BigDecimal.ZERO);
        account.setAvailableBalance(BigDecimal.ZERO);
        account.setLockedBalance(BigDecimal.ZERO);
        return accountRepo.save(account);
    }

    public List<LedgerEntry> getAuditTrail(String userId) {
        return ledgerRepo.findByAccountIdUserId(userId);
    }


    public Map<Currency, BigDecimal> getAllAvailableBalances(String userId) {
        Map<Currency, BigDecimal> balances = new HashMap<>();
        for (Currency c : Currency.values()) {
            BigDecimal bal = getAvailableBalance(userId, c);
            if (bal.compareTo(BigDecimal.ZERO) != 0) {
                balances.put(c, bal);
            }
        }
        return balances;
    }
}