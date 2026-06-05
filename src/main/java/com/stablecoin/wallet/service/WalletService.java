package com.stablecoin.wallet.service;

import com.stablecoin.wallet.dto.*;
import com.stablecoin.wallet.model.*;
import com.stablecoin.wallet.repository.*;
import com.stablecoin.wallet.util.JsonUtils;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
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
    private final AccountRepository accountRepo;
    private final UserRepository userRepository;
    private final RateLimiterRegistry rateLimiterRegistry;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    //RATE LIMIT + KYC
    private void checkRateLimitAndKyc(String userId) {
        var rateLimiter = rateLimiterRegistry.rateLimiter("wallet-transactions");
        if (!rateLimiter.acquirePermission()) {
            throw new IllegalStateException("Rate limit exceeded. Please try again later.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        if (!user.isKycCompleted()) {
            throw new IllegalStateException("KYC verification is required");
        }
    }

    //BALANCE METHODS
    public BigDecimal getAvailableBalance(String userId, Currency currency) {
        Account acc = getOrCreateAccount(userId, currency);
        return acc.getAvailableBalance();
    }

    public BigDecimal getLedgerBalance(String userId, Currency currency) {
        return ledgerRepo.sumAmountByAccountId(userId, currency);
    }

    public BigDecimal getLockedBalance(String userId, Currency currency) {
        Account acc = getOrCreateAccount(userId, currency);
        return acc.getLockedBalance();
    }

    public Account getAccount(String userId, Currency currency) {
        return getOrCreateAccount(userId, currency);
    }

    private Account getOrCreateAccount(String userId, Currency currency) {
        return accountRepo.findById(AccountId.of(userId, currency))
                .orElseGet(() -> createNewAccount(userId, currency));
    }

    private Account createNewAccount(String userId, Currency currency) {
        Account account = new Account();
        account.setId(AccountId.of(userId, currency));
        return accountRepo.save(account);
    }

    //BALANCE ADJUSTMENT HELPERS
    private void createLedgerEntry(String txId, String userId, Currency currency,
                                   BigDecimal amount, String description, String externalRef) {
        LedgerEntry entry = new LedgerEntry();
        entry.setTransactionId(txId);
        entry.setAccountId(AccountId.of(userId, currency));
        entry.setAmount(amount);
        entry.setDescription(description);
        entry.setExternalRef(externalRef);
        ledgerRepo.save(entry);

        adjustMaterializedBalance(userId, currency, amount, BigDecimal.ZERO);
    }

    private void adjustMaterializedBalance(String userId, Currency currency,
                                           BigDecimal deltaLedger, BigDecimal deltaLocked) {
        ledgerRepo.adjustBalances(userId, currency, deltaLedger, deltaLocked);
    }

    //HOLD MANAGEMENT
    private void placeHold(String userId, Currency currency, BigDecimal amount, String reason) {
        adjustMaterializedBalance(userId, currency, BigDecimal.ZERO, amount);
        log.info("Hold placed - User: {} | Currency: {} | Amount: {} | Reason: {}",
                userId, currency, amount, reason);
    }

    private void releaseHold(String userId, Currency currency, BigDecimal amount) {
        adjustMaterializedBalance(userId, currency, BigDecimal.ZERO, amount.negate());
        log.info("Hold released - User: {} | Currency: {} | Amount: {}", userId, currency, amount);
    }

    //DEPOSIT
    @Transactional
    public WalletTransaction deposit(DepositRequest req) {
        if (txRepo.existsByExternalReference(req.getExternalRef())) {
            log.info("Idempotent deposit detected for ref: {}", req.getExternalRef());
            return txRepo.findByExternalReference(req.getExternalRef()).orElseThrow();
        }

        String txId = UUID.randomUUID().toString();

        createLedgerEntry(txId, req.getUserId(), req.getCurrency(), req.getAmount(),
                "Deposit", req.getExternalRef());

        createLedgerEntry(txId, "SYSTEM", req.getCurrency(), req.getAmount().negate(),
                "Deposit source", req.getExternalRef());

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

        // Place temporary hold
        placeHold(req.getUserId(), req.getCurrency(), req.getAmount(), "Pending Withdrawal");

        String txId = UUID.randomUUID().toString();

        createLedgerEntry(txId, req.getUserId(), req.getCurrency(), req.getAmount().negate(),
                "Withdrawal", req.getExternalRef());

        createLedgerEntry(txId, "SYSTEM", req.getCurrency(), req.getAmount(),
                "Withdrawal destination", req.getExternalRef());

        // Release hold after successful ledger update
        releaseHold(req.getUserId(), req.getCurrency(), req.getAmount());

        WalletTransaction tx = createAndSaveTransaction(txId, req.getUserId(),
                TransactionType.WITHDRAWAL, req.getCurrency(), req.getAmount(),
                null, req.getExternalRef(), null);

        publishOutboxEvent(txId, "TransactionCompleted", tx);
        log.info("Withdrawal completed: {} | Amount: {} {}", txId, req.getAmount(), req.getCurrency());
        return tx;
    }

    //CONVERSION
    @Transactional
    public WalletTransaction convert(ConvertRequest req) {
        checkRateLimitAndKyc(req.getUserId());
        ledgerRepo.findForUpdate(req.getUserId(), req.getFromCurrency());

        BigDecimal available = getAvailableBalance(req.getUserId(), req.getFromCurrency());
        if (available.compareTo(req.getAmount()) < 0) {
            throw new IllegalStateException("Insufficient available balance for conversion");
        }

        BigDecimal toAmount = req.getAmount().multiply(req.getRate());
        String txId = UUID.randomUUID().toString();

        // Place hold on source
        placeHold(req.getUserId(), req.getFromCurrency(), req.getAmount(), "Pending Conversion");

        createLedgerEntry(txId, req.getUserId(), req.getFromCurrency(), req.getAmount().negate(),
                "Conversion out: " + req.getFromCurrency() + "->" + req.getToCurrency(), null);

        createLedgerEntry(txId, req.getUserId(), req.getToCurrency(), toAmount,
                "Conversion in: " + req.getFromCurrency() + "->" + req.getToCurrency(), null);

        releaseHold(req.getUserId(), req.getFromCurrency(), req.getAmount());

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
        WalletTransaction reversal = reverse(req);
        reversal.setType(TransactionType.REFUND);
        txRepo.save(reversal);
        log.info("Refund processed for original tx: {}", req.getOriginalTransactionId());
        return reversal;
    }

    //RECONCILIATION
    @Transactional
    public WalletTransaction reconcile(String externalRef, Currency currency,
                                       BigDecimal expectedAmount, String notes) {

        String txId = UUID.randomUUID().toString();

        BigDecimal ledgerTotal = ledgerRepo.findByExternalRef(externalRef).stream()
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal difference = expectedAmount.subtract(ledgerTotal);

        createLedgerEntry(txId, "RECONCILIATION", currency, difference,
                "Reconciliation adjustment: " + notes, externalRef);

        createLedgerEntry(txId, "SYSTEM", currency, difference.negate(),
                "Reconciliation balancing", externalRef);

        WalletTransaction tx = createAndSaveTransaction(txId, "SYSTEM",
                TransactionType.RECONCILIATION, currency, difference,
                null, externalRef, null);

        publishOutboxEvent(txId, "ReconciliationCompleted", tx);
        log.info("Reconciliation completed for {} | Difference: {}", externalRef, difference);
        return tx;
    }

    //HELPER METHODS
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

    //CONSISTENCY VERIFICATION JOB
    @Scheduled(fixedRate = 300000) // Every 5 minutes
    @Transactional(readOnly = true)
    public void verifyBalanceConsistency() {
        log.info("Starting balance consistency verification...");
        int mismatchCount = 0;

        List<Account> accounts = accountRepo.findAll();
        for (Account account : accounts) {
            BigDecimal ledger = getLedgerBalance(account.getId().getUserId(), account.getId().getCurrency());
            BigDecimal expectedAvailable = ledger.subtract(account.getLockedBalance());

            if (ledger.compareTo(account.getLedgerBalance()) != 0 ||
                    expectedAvailable.compareTo(account.getAvailableBalance()) != 0) {

                log.error("BALANCE INCONSISTENCY DETECTED! User: {}, Currency: {}",
                        account.getId().getUserId(), account.getId().getCurrency());
                mismatchCount++;
            }
        }

        if (mismatchCount == 0) {
            log.info("Balance consistency check passed successfully.");
        } else {
            log.warn("Balance consistency check found {} mismatches.", mismatchCount);
        }
    }
}