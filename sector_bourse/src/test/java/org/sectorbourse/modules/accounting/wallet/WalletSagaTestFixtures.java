/*
 * 职责：用于钱包传奇服务和适配器测试的共享确定性固定装置。
 * 边界：Fixture 不进入生产 JAR，提供确定性输入且不得泄漏共享可变状态。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.MandatoryObligationsPort;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletLedgerPort;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletPort;
import org.sectorbourse.contracts.wallet.WalletSagaJournal;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSnapshot;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 用于钱包传奇服务和适配器测试的共享确定性固定装置。 */
final class WalletSagaTestFixtures {
  static final String ACCOUNT_ID = "player-fleet";
  static final String WALLET_INTENT_ID = "wallet-intent-1";
  static final String REPAYMENT_INTENT_ID = "repayment-intent-1";

  private WalletSagaTestFixtures() {}

  static Money credits(long wholeCredits) {
    return Money.ofCredits(wholeCredits);
  }

  static TestContext context(long walletBalance) {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ScriptedWalletPort wallet = new ScriptedWalletPort(walletBalance);
    RecordingJournal journal = new RecordingJournal();
    FaultingLedgerPort ledgerPort =
        new FaultingLedgerPort(new InMemoryLedgerWalletPort(ledger, ACCOUNT_ID));
    MutableObligations obligations = new MutableObligations(Money.zero());
    WalletSagaService service =
        new WalletSagaService(wallet, journal, ledgerPort, obligations, ACCOUNT_ID);
    return new TestContext(ledger, wallet, journal, ledgerPort, obligations, service);
  }

  static void seedLiability(
      InMemoryLedgerService ledger, AccountCode liability, Money amount, String id, long tick) {
    LedgerTransaction transaction =
        new LedgerTransaction(
            id,
            ACCOUNT_ID,
            "idem/" + id,
            tick,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            null,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.REALIZED_PNL, amount),
                LedgerPosting.credit(liability, amount)));
    LedgerCommitResult result = ledger.commit(transaction);
    if (!result.accepted()) {
      throw new AssertionError("Failed to seed liability: " + result);
    }
  }

  static void seedCash(InMemoryLedgerService ledger, Money amount, String id, long tick) {
    LedgerTransaction transaction =
        new LedgerTransaction(
            id,
            ACCOUNT_ID,
            "idem/" + id,
            tick,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            null,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, amount),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
    LedgerCommitResult result = ledger.commit(transaction);
    if (!result.accepted()) {
      throw new AssertionError("Failed to seed cash: " + result);
    }
  }

  static WalletSagaService service(TestContext context) {
    return new WalletSagaService(
        context.wallet, context.journal, context.ledgerPort, context.obligations, ACCOUNT_ID);
  }

  static final class TestContext {
    final InMemoryLedgerService ledger;
    final ScriptedWalletPort wallet;
    final RecordingJournal journal;
    final FaultingLedgerPort ledgerPort;
    final MutableObligations obligations;
    final WalletSagaService service;

    TestContext(
        InMemoryLedgerService ledger,
        ScriptedWalletPort wallet,
        RecordingJournal journal,
        FaultingLedgerPort ledgerPort,
        MutableObligations obligations,
        WalletSagaService service) {
      this.ledger = ledger;
      this.wallet = wallet;
      this.journal = journal;
      this.ledgerPort = ledgerPort;
      this.obligations = obligations;
      this.service = service;
    }
  }

  static final class ScriptedWalletPort implements WalletPort {
    private final Map<String, Money> balances = new HashMap<String, Money>();
    private final Map<String, AppliedAction> applied = new HashMap<String, AppliedAction>();
    private int applyCalls;
    private boolean failNextApplyBeforeMutation;
    private boolean failNextApplyAfterMutation;
    private boolean failNextObserve;

    ScriptedWalletPort(long initialBalance) {
      balances.put(ACCOUNT_ID, credits(initialBalance));
    }

    void failNextApplyBeforeMutation() {
      failNextApplyBeforeMutation = true;
    }

    void failNextApplyAfterMutation() {
      failNextApplyAfterMutation = true;
    }

    void failNextObserve() {
      failNextObserve = true;
    }

    void setBalance(long wholeCredits) {
      balances.put(ACCOUNT_ID, credits(wholeCredits));
    }

    int applyCalls() {
      return applyCalls;
    }

    Money balance() {
      return balances.get(ACCOUNT_ID);
    }

    @Override
    public WalletSnapshot observe(String accountId) throws WalletSagaPortException {
      if (failNextObserve) {
        failNextObserve = false;
        throw new WalletSagaPortException("injected wallet observe failure");
      }
      Money balance = balances.get(Objects.requireNonNull(accountId, "accountId"));
      if (balance == null) {
        throw new WalletSagaPortException("unknown test wallet account");
      }
      return new WalletSnapshot(accountId, balance);
    }

    @Override
    public void applyExact(String accountId, Money expectedWalletDelta, String actionId)
        throws WalletSagaPortException {
      applyCalls++;
      if (failNextApplyBeforeMutation) {
        failNextApplyBeforeMutation = false;
        throw new WalletSagaPortException("injected wallet rejection");
      }
      AppliedAction previous = applied.get(actionId);
      if (previous != null) {
        if (previous.matches(accountId, expectedWalletDelta)) {
          return;
        }
        throw new WalletSagaPortException("conflicting test wallet action");
      }
      Money current = balances.get(accountId);
      if (current == null) {
        throw new WalletSagaPortException("unknown test wallet account");
      }
      Money next = current.plus(expectedWalletDelta);
      if (next.isNegative()) {
        throw new WalletSagaPortException("insufficient test wallet balance");
      }
      balances.put(accountId, next);
      applied.put(actionId, new AppliedAction(accountId, expectedWalletDelta));
      if (failNextApplyAfterMutation) {
        failNextApplyAfterMutation = false;
        throw new WalletSagaPortException("injected uncertain wallet failure");
      }
    }
  }

  private static final class AppliedAction {
    private final String accountId;
    private final Money delta;

    private AppliedAction(String accountId, Money delta) {
      this.accountId = accountId;
      this.delta = delta;
    }

    private boolean matches(String candidateAccountId, Money candidateDelta) {
      return accountId.equals(candidateAccountId) && delta.equals(candidateDelta);
    }
  }

  static final class RecordingJournal implements WalletSagaJournal {
    private final Map<String, WalletIntent> intents = new TreeMap<String, WalletIntent>();
    private final List<WalletIntent> saved = new ArrayList<WalletIntent>();
    private final List<WalletPersistenceScopeV1> scopes = new ArrayList<WalletPersistenceScopeV1>();
    private int saveCalls;
    private int terminalCacheSaves;
    private int findAllCalls;
    private int failOnSaveNumber = -1;
    private boolean failFindAll;

    void failOnSave(int oneBasedSaveNumber) {
      failOnSaveNumber = oneBasedSaveNumber;
    }

    void clearFailures() {
      failOnSaveNumber = -1;
      failFindAll = false;
    }

    void failFindAll(boolean fail) {
      failFindAll = fail;
    }

    int saveCalls() {
      return saveCalls;
    }

    int findAllCalls() {
      return findAllCalls;
    }

    List<WalletIntent> savedIntents() {
      return Collections.unmodifiableList(new ArrayList<WalletIntent>(saved));
    }

    List<WalletPersistenceScopeV1> saveScopes() {
      return Collections.unmodifiableList(new ArrayList<WalletPersistenceScopeV1>(scopes));
    }

    int terminalCacheSaves() {
      return terminalCacheSaves;
    }

    @Override
    public Optional<WalletIntent> find(String walletIntentId) {
      return Optional.ofNullable(intents.get(walletIntentId));
    }

    @Override
    public void save(WalletIntent intent) throws WalletSagaPortException {
      save(intent, WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
    }

    @Override
    public void save(WalletIntent intent, WalletPersistenceScopeV1 scope)
        throws WalletSagaPortException {
      saveCalls++;
      if (saveCalls == failOnSaveNumber) {
        throw new WalletSagaPortException("injected journal save failure");
      }
      intents.put(intent.walletIntentId(), intent);
      saved.add(intent);
      scopes.add(scope);
    }

    @Override
    public void saveTerminalRecoverable(WalletIntent intent) {
      terminalCacheSaves++;
      intents.put(intent.walletIntentId(), intent);
      saved.add(intent);
    }

    @Override
    public List<WalletIntent> findAll() throws WalletSagaPortException {
      findAllCalls++;
      if (failFindAll) {
        throw new WalletSagaPortException("injected journal enumeration failure");
      }
      return Collections.unmodifiableList(new ArrayList<WalletIntent>(intents.values()));
    }
  }

  static final class FaultingLedgerPort implements WalletLedgerPort {
    private final WalletLedgerPort delegate;
    private final List<LedgerTransactionKind> committedKinds =
        new ArrayList<LedgerTransactionKind>();
    private LedgerTransactionKind failNextKind;

    FaultingLedgerPort(WalletLedgerPort delegate) {
      this.delegate = delegate;
    }

    void failNext(LedgerTransactionKind kind) {
      failNextKind = kind;
    }

    void clearFailures() {
      failNextKind = null;
    }

    List<LedgerTransactionKind> committedKinds() {
      return Collections.unmodifiableList(new ArrayList<LedgerTransactionKind>(committedKinds));
    }

    @Override
    public LedgerCommitResult commit(LedgerTransaction transaction) throws WalletSagaPortException {
      if (transaction.kind() == failNextKind) {
        failNextKind = null;
        throw new WalletSagaPortException("injected ledger commit failure");
      }
      LedgerCommitResult result = delegate.commit(transaction);
      if (result.accepted()) {
        committedKinds.add(transaction.kind());
      }
      return result;
    }

    @Override
    public Money netDebit(String accountId, AccountCode accountCode)
        throws WalletSagaPortException {
      return delegate.netDebit(accountId, accountCode);
    }

    @Override
    public boolean hasCommittedTransaction(String accountId, String transactionId)
        throws WalletSagaPortException {
      return delegate.hasCommittedTransaction(accountId, transactionId);
    }
  }

  static final class MutableObligations implements MandatoryObligationsPort {
    private Money amount;

    MutableObligations(Money amount) {
      this.amount = amount;
    }

    void set(Money replacement) {
      amount = replacement;
    }

    @Override
    public Money unfundedMandatoryObligation(String accountId) {
      Objects.requireNonNull(accountId, "accountId");
      return amount;
    }
  }
}
