package com.stablecoin.wallet;

import com.stablecoin.wallet.dto.*;
import com.stablecoin.wallet.model.*;
import com.stablecoin.wallet.repository.*;
import com.stablecoin.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WalletServiceTest {

	@Autowired
	private WalletService walletService;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private LedgerRepository ledgerRepository;

	private final String userId = "user-001";
	private final String externalRef = "ext-test-";

	@BeforeEach
	void setUp() {
		// Create test user with KYC completed
		User user = new User();
		user.setId(userId);
		user.setEmail("test@example.com");
		user.setPassword("$2a$12$..."); // hashed
		user.setFullName("Test User");
		user.setEnabled(true);
		user.setKycCompleted(true);
		userRepository.save(user);
	}

	@Test
	void testFullDepositAndBalanceCheck() {
		DepositRequest req = new DepositRequest();
		req.setUserId(userId);
		req.setCurrency(Currency.USD);
		req.setAmount(new BigDecimal("5000.00"));
		req.setExternalRef(externalRef + "dep001");

		WalletTransaction tx = walletService.deposit(req);

		assertNotNull(tx);
		assertEquals(TransactionStatus.COMPLETED, tx.getStatus());
		assertEquals(TransactionType.DEPOSIT, tx.getType());

		BigDecimal balance = walletService.getAvailableBalance(userId, Currency.USD);
		assertEquals(0, new BigDecimal("5000.00").compareTo(balance));
	}

	@Test
	void testWithdrawal() {
		// First deposit
		walletService.deposit(createDepositRequest("dep002", new BigDecimal("2000")));

		WithdrawRequest wd = new WithdrawRequest();
		wd.setUserId(userId);
		wd.setCurrency(Currency.USD);
		wd.setAmount(new BigDecimal("750.00"));
		wd.setExternalRef(externalRef + "wd001");

		WalletTransaction tx = walletService.withdraw(wd);

		assertEquals(TransactionType.WITHDRAWAL, tx.getType());
		assertEquals(0, new BigDecimal("1250.00").compareTo(walletService.getAvailableBalance(userId, Currency.USD)));
	}

	@Test
	void testInsufficientBalance() {
		walletService.deposit(createDepositRequest("dep003", new BigDecimal("100")));

		WithdrawRequest wd = new WithdrawRequest();
		wd.setUserId(userId);
		wd.setCurrency(Currency.USD);
		wd.setAmount(new BigDecimal("500"));
		wd.setExternalRef(externalRef + "wd-fail");

		assertThrows(IllegalStateException.class, () -> walletService.withdraw(wd));
	}

	@Test
	void testCurrencyConversion() {
		walletService.deposit(createDepositRequest("dep004", new BigDecimal("1000")));

		ConvertRequest conv = new ConvertRequest();
		conv.setUserId(userId);
		conv.setFromCurrency(Currency.USD);
		conv.setToCurrency(Currency.EUR);
		conv.setAmount(new BigDecimal("400"));
		conv.setRate(new BigDecimal("0.92"));

		WalletTransaction tx = walletService.convert(conv);

		assertEquals(TransactionType.CONVERSION, tx.getType());
		assertEquals(0, new BigDecimal("600").compareTo(walletService.getAvailableBalance(userId, Currency.USD)));
		assertEquals(0, new BigDecimal("368").compareTo(walletService.getAvailableBalance(userId, Currency.EUR)));
	}

	@Test
	void testReversal() {
		// Setup
		DepositRequest dep = createDepositRequest("dep005", new BigDecimal("1000"));
		WalletTransaction depositTx = walletService.deposit(dep);

		ReverseRequest rev = new ReverseRequest();
		rev.setOriginalTransactionId(depositTx.getId());
		rev.setUserId(userId);
		rev.setReason("Customer requested refund");

		WalletTransaction reversal = walletService.reverse(rev);

		assertEquals(TransactionStatus.REVERSED, reversal.getStatus());
		assertEquals(0, BigDecimal.ZERO.compareTo(walletService.getAvailableBalance(userId, Currency.USD)));
	}

	@Test
	void testRefund() {
		DepositRequest dep = createDepositRequest("dep006", new BigDecimal("800"));
		WalletTransaction depositTx = walletService.deposit(dep);

		ReverseRequest req = new ReverseRequest();
		req.setOriginalTransactionId(depositTx.getId());
		req.setUserId(userId);
		req.setReason("Refund due to error");

		WalletTransaction refundTx = walletService.refund(req);

		assertEquals(TransactionType.REFUND, refundTx.getType());
		assertEquals(TransactionStatus.REVERSED, refundTx.getStatus());
	}

	@Test
	void testReconciliation() {
		// Initial deposit
		walletService.deposit(createDepositRequest("dep007", new BigDecimal("5000")));

		WalletTransaction rec = walletService.reconcile(
				"dep007",
				Currency.USD,
				new BigDecimal("5200"),  // Bank shows 200 more
				"Bank statement adjustment"
		);

		assertEquals(TransactionType.RECONCILIATION, rec.getType());
		assertEquals(0, new BigDecimal("5200").compareTo(walletService.getAvailableBalance(userId, Currency.USD)));
	}

	@Test
	void testIdempotency() {
		DepositRequest req = createDepositRequest("dep008", new BigDecimal("1500"));

		WalletTransaction tx1 = walletService.deposit(req);
		WalletTransaction tx2 = walletService.deposit(req); // Same externalRef

		assertEquals(tx1.getId(), tx2.getId()); // Should return same transaction
	}

	@Test
	void testGetAllBalances() {
		walletService.deposit(createDepositRequest("dep009", new BigDecimal("1000")));
		walletService.deposit(createDepositRequest("dep010", new BigDecimal("200000"), Currency.NGN));

		Map<Currency, BigDecimal> balances = walletService.getAllAvailableBalances(userId);

		assertTrue(balances.containsKey(Currency.USD));
		assertTrue(balances.containsKey(Currency.NGN));
		assertEquals(2, balances.size());
	}

	@Test
	void testAuditTrail() {
		walletService.deposit(createDepositRequest("dep011", new BigDecimal("3000")));

		List<LedgerEntry> audit = walletService.getAuditTrail(userId);

		assertFalse(audit.isEmpty());
		assertTrue(audit.stream().anyMatch(e -> e.getDescription().contains("Deposit")));
	}

	//HELPER METHODS

	private DepositRequest createDepositRequest(String ref, BigDecimal amount) {
		return createDepositRequest(ref, amount, Currency.USD);
	}

	private DepositRequest createDepositRequest(String ref, BigDecimal amount, Currency currency) {
		DepositRequest req = new DepositRequest();
		req.setUserId(userId);
		req.setCurrency(currency);
		req.setAmount(amount);
		req.setExternalRef(externalRef + ref);
		return req;
	}
}