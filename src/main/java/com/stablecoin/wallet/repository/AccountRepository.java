package com.stablecoin.wallet.repository;

import com.stablecoin.wallet.model.Account;
import com.stablecoin.wallet.model.AccountId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AccountRepository extends JpaRepository<Account, AccountId> {
}
