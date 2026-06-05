package com.stablecoin.wallet.repository;

import com.stablecoin.wallet.model.WalletTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface TransactionRepository extends JpaRepository<WalletTransaction, String> {
    Optional<WalletTransaction> findByExternalReference(String externalRef);
    boolean existsByExternalReference(String externalRef);
}
