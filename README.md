# Stablecoin
Multi-Currency Stablecoin Wallet &amp; Ledger

This Application supports deposits, withdrawals, currency conversions, reversals, refunds, and reconciliation while maintaining strict financial integrity through double-entry accounting.
The architecture emphasizes ledger correctness, auditability, idempotency, and resilience — critical requirements for any financial system handling real value.
Core Technologies

Backend: Spring Boot 3 + Java 17
Database: PostgreSQL (with H2 for tests)
Messaging: Kafka (via Outbox Pattern)
Security: JWT + BCrypt + Rate Limiting (Resilience4j)
Accounting: Immutable double-entry ledger


1. How Balances Are Calculated and Stored

No single "balance" column is trusted as source of truth.
Balances are derived by summing all ledger_entries for a given (user_id, currency) pair.
The accounts table maintains a materialized (cached) balance for fast reads, but all mutations go through the ledger first.
This design guarantees that even if the accounts.balance becomes inconsistent, the true balance can always be recalculated from the immutable ledger.

SQLSELECT COALESCE(SUM(amount), 0)
FROM ledger_entries
WHERE user_id = ? AND currency = ?;

2. Double-Entry Bookkeeping
   Every financial transaction creates at least two opposing ledger entries that sum to zero:

Deposit: Credit User Wallet + Debit SYSTEM/External
Withdrawal: Debit User Wallet + Credit SYSTEM/External
Conversion: Debit Source Currency + Credit Target Currency (internal transfer)
Reversal/Refund: Negative of all original entries

This ensures the accounting equation (Assets = Liabilities + Equity) always holds and prevents phantom money or ledger mismatches.

3. Transaction Flows
   Deposit:

Idempotency check via externalRef
Create two ledger entries (User Credit + System Debit)
Save business transaction
Publish event via Outbox → Kafka

Withdrawal:

Idempotency check
Pessimistic lock on source account
Balance check
Create two opposing ledger entries
Commit transaction

Conversion:

Lock source currency
Validate balance
Create two entries (debit source, credit target)
Record conversion rate

Reversal / Refund:

Load original transaction
Lock affected accounts
Generate reversing entries (negate all original amounts)
Mark original as REVERSED


4. Idempotency and Duplicate Request Handling

Every external-facing operation (deposit, withdraw, etc.) accepts an externalReference.
Before processing, the system checks transactions.external_reference.
If found → return the existing transaction (idempotent response).
This safely handles retries from clients or payment providers.


5. Concurrency Control & Race Condition Prevention

Pessimistic Locking: findForUpdate() + @Lock(PESSIMISTIC_WRITE) on critical paths (withdraw, convert, reverse).
Database Transactions: @Transactional with proper isolation.
Idempotency keys as secondary protection.
Per-user business locks (if needed in future distributed setup).

This combination makes double-spending practically impossible.

6. Reconciliation Processes and Discrepancy Handling
   The system supports external reconciliation:

reconcile(externalRef, expectedAmount, notes) compares the ledger total against the provider’s expected amount.
Any difference triggers an automatic adjustment entry (with double-entry balancing).
All adjustments are recorded with full audit trail and published to Kafka.
This allows finance teams to correct mismatches caused by provider-side failures, fees, or timing issues.


7. Scalability, Fault Tolerance, and Observability

Scalability: Sharding by user_id, CQRS-ready (ledger = write model, materialized views = read model), horizontal scaling via multiple instances.
Fault Tolerance: Outbox Pattern ensures events are not lost even if Kafka is down. All operations are transactional.
Observability: OpenTelemetry tracing, structured logging, Actuator endpoints, immutable audit trail.
Rate Limiting: Resilience4j protects against abuse.


Discussion Prompts:

Would you maintain an available balance and ledger balance? Why?
Yes.

Ledger Balance = Sum of all ledger_entries (immutable source of truth).
Available Balance = Ledger Balance minus any pending/locked amounts (e.g., pending withdrawals, holds).
This separation allows real-time UX while keeping accounting rock-solid.

How would you handle provider callbacks arriving multiple times?
Using idempotency keys (externalReference). The system checks existence before processing. Duplicate callbacks are safely ignored or returned with the original result.
How would you reverse only one leg of a failed conversion?
Create a partial reversal method that accepts specific legs (e.g., only reverse the source debit). This would still maintain overall ledger balance by creating compensating entries.
How would you rebuild balances if the balance table becomes corrupted?
Run a reconciliation job:
SQLUPDATE accounts a
SET balance = (
SELECT COALESCE(SUM(le.amount), 0)
FROM ledger_entries le
WHERE le.user_id = a.user_id AND le.currency = a.currency
);
This is safe because the ledger is the source of truth.
How would you detect ledger inconsistencies automatically?

Daily reconciliation jobs that compare total system assets vs liabilities.
Check that every transaction has balanced ledger entries (SUM(amount) = 0 GROUP BY transaction_id).
Monitor for negative balances or orphaned entries using scheduled alerts.

How would you design for 10 million transactions per day?

Sharding by user_id or transaction_id range.
CQRS + Event Sourcing (Ledger as event store).
Read replicas for balance queries.
Kafka partitioning + consumer groups.
Materialized views / Redis cache for hot balances.
Asynchronous processing for non-critical paths.
Database partitioning + proper indexing.