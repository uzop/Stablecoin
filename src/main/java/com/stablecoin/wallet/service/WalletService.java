package com.stablecoin.wallet.service;

import com.stablecoin.wallet.dto.ConvertRequest;
import com.stablecoin.wallet.dto.DepositRequest;
import com.stablecoin.wallet.dto.ReverseRequest;
import com.stablecoin.wallet.dto.WithdrawRequest;
import com.stablecoin.wallet.model.*;
import com.stablecoin.wallet.repository.LedgerRepository;
import com.stablecoin.wallet.repository.OutboxRepository;
import com.stablecoin.wallet.repository.TransactionRepository;
import com.stablecoin.wallet.util.JsonUtils;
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

    //DEPOSIT

    @Transactional
    public WalletTransaction deposit(DepositRequest req) {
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

        // Strong pessimistic locking to prevent double-spending
        ledgerRepo.findForUpdate(req.getUserId(), req.getCurrency());

        AccountId accountId = AccountId.of(req.getUserId(), req.getCurrency());
        BigDecimal currentBalance = getBalance(accountId);

        if (currentBalance.compareTo(req.getAmount()) < 0) {
            throw new IllegalStateException("Insufficient balance for withdrawal");
        }

        String txId = UUID.randomUUID().toString();

        // Double-entry
        createLedgerEntry(txId, req.getUserId(), req.getCurrency(), req.getAmount().negate(),
                "Withdrawal", req.getExternalRef());        // Debit user

        createLedgerEntry(txId, "SYSTEM", req.getCurrency(), req.getAmount(),
                "Withdrawal destination", req.getExternalRef());    // Credit external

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
        // Lock source currency account
        ledgerRepo.findForUpdate(req.getUserId(), req.getFromCurrency());

        AccountId fromAccount = AccountId.of(req.getUserId(), req.getFromCurrency());
        BigDecimal currentBalance = getBalance(fromAccount);

        if (currentBalance.compareTo(req.getAmount()) < 0) {
            throw new IllegalStateException("Insufficient balance for conversion");
        }

        BigDecimal toAmount = req.getAmount().multiply(req.getRate());
        String txId = UUID.randomUUID().toString();

        createLedgerEntry(txId, req.getUserId(), req.getFromCurrency(), req.getAmount().negate(),
                "Conversion out: " + req.getFromCurrency() + "->" + req.getToCurrency(), null);

        createLedgerEntry(txId, req.getUserId(), req.getToCurrency(), toAmount,
                "Conversion in: " + req.getFromCurrency() + "->" + req.getToCurrency(), null);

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
        WalletTransaction original = txRepo.findById(req.getOriginalTransactionId())
                .orElseThrow(() -> new IllegalArgumentException("Original transaction not found"));

        if (original.getStatus() == TransactionStatus.REVERSED) {
            throw new IllegalStateException("Transaction already reversed");
        }

        // Lock the affected accounts for safety
        ledgerRepo.findForUpdate(original.getUserId(), Currency.valueOf(original.getSourceCurrency()));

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

        WalletTransaction reversal = createAndSaveTransaction(reversalTxId, original.getUserId(),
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
        LedgerEntry entry = new LedgerEntry();
        entry.setTransactionId(txId);
        entry.setAccountId(AccountId.of(userId, currency));
        entry.setAmount(amount);
        entry.setDescription(description);
        entry.setExternalRef(externalRef);
        ledgerRepo.save(entry);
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


    public BigDecimal getBalance(String userId, Currency currency) {
        return ledgerRepo.sumAmountByAccountId(userId, currency);
    }

    private BigDecimal getBalance(AccountId accountId) {
        return ledgerRepo.sumAmountByAccountId(accountId);
    }

    public List<LedgerEntry> getAuditTrail(String userId) {
        return ledgerRepo.findByAccountIdUserId(userId);
    }


    public Map<Currency, BigDecimal> getAllBalances(String userId) {
        Map<Currency, BigDecimal> balances = new HashMap<>();

        // Query balances for all supported currencies
        for (Currency currency : Currency.values()) {
            BigDecimal balance = getBalance(userId, currency);
            if (balance.compareTo(BigDecimal.ZERO) != 0) {
                balances.put(currency, balance);
            }
        }

        log.info("Retrieved all balances for user: {} | Currencies: {}", userId, balances.keySet());
        return balances;
    }
}
