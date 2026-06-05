package com.stablecoin.wallet.repository;

import com.stablecoin.wallet.model.AccountId;
import com.stablecoin.wallet.model.Currency;
import com.stablecoin.wallet.model.LedgerEntry;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

@Repository
public interface LedgerRepository extends JpaRepository<LedgerEntry, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM LedgerEntry l WHERE l.accountId.userId = :userId AND l.accountId.currency = :currency")
    List<LedgerEntry> findForUpdate(String userId, Currency currency);

    @Query("SELECT COALESCE(SUM(l.amount), 0) FROM LedgerEntry l WHERE l.accountId.userId = :userId AND l.accountId.currency = :currency")
    BigDecimal sumAmountByAccountId(@Param("userId") String userId, @Param("currency") Currency currency);

    @Query("SELECT l FROM LedgerEntry l WHERE l.accountId.userId = :userId ORDER BY l.timestamp DESC")
    List<LedgerEntry> findByAccountIdUserId(@Param("userId") String userId);

    // For the withdraw method
    default BigDecimal sumAmountByAccountId(AccountId accountId) {
        return sumAmountByAccountId(accountId.getUserId(), accountId.getCurrency());
    }
    // Find ledger entries by transaction ID (used in reversal)
    List<LedgerEntry> findByTransactionId(String transactionId);

    List<LedgerEntry> findByExternalRef(String externalRef);

    @Modifying
    @Query("UPDATE Account a SET " +
            "a.ledgerBalance = a.ledgerBalance + :deltaLedger, " +
            "a.lockedBalance = a.lockedBalance + :deltaLocked, " +
            "a.availableBalance = a.ledgerBalance + :deltaLedger - a.lockedBalance - :deltaLocked, " +
            "a.updatedAt = CURRENT_TIMESTAMP " +
            "WHERE a.id.userId = :userId AND a.id.currency = :currency")
    void adjustBalances(@Param("userId") String userId,
                        @Param("currency") Currency currency,
                        @Param("deltaLedger") BigDecimal deltaLedger,
                        @Param("deltaLocked") BigDecimal deltaLocked);
}