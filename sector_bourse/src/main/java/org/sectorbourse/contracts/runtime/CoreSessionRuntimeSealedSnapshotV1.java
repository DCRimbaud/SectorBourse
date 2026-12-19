/*
 * 职责：把账户域身份/状态、sealed fill portfolio、公司生命周期与终止存储组合为可恢复快照。
 * 边界：不包含旧完整市场历史，不保存 UI 状态，也不写 StateStore；只证明当前可恢复闭包。
 * 失败语义：generation、订单成交证据、预留/持仓/终止闭包或归档身份不闭合时拒绝构造。
 */
package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;

/** 可直接恢复 CoreSessionRuntime 的有界 sealed 快照。 */
public final class CoreSessionRuntimeSealedSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_CORE_SESSION_RUNTIME_SEALED_SNAPSHOT_V1";
  private static final Comparator<RuntimeOrderFillEvidenceV1> BY_LOT_VERSION =
      new Comparator<RuntimeOrderFillEvidenceV1>() {
        @Override
        public int compare(RuntimeOrderFillEvidenceV1 left, RuntimeOrderFillEvidenceV1 right) {
          return Long.compare(left.resultingLotVersion(), right.resultingLotVersion());
        }
      };

  private final RuntimeAccountsPersistenceSnapshotV1 accounts;
  private final RuntimeFillSealedPortfolioSnapshotV1 fillPortfolio;
  private final CompanyLifecycleSnapshotV1 companyLifecycle;
  private final TerminationEventSnapshotV1 terminationEvents;
  private final TerminationStoreSnapshotV1 terminationStore;
  private final String stateHash;

  /**
   * 创建经过跨 owner 闭包校验的 sealed 运行时快照。
   *
   * @param accounts 账户身份、预占策略、账本、持仓与订单
   * @param fillPortfolio 有界近期成交与旧前缀封条归档
   * @param companyLifecycle 公司生命周期状态与事件
   * @param terminationEvents 终止事件快照
   * @param terminationStore 终止价格、计划、报价和结算存储
   */
  public CoreSessionRuntimeSealedSnapshotV1(
      RuntimeAccountsPersistenceSnapshotV1 accounts,
      RuntimeFillSealedPortfolioSnapshotV1 fillPortfolio,
      CompanyLifecycleSnapshotV1 companyLifecycle,
      TerminationEventSnapshotV1 terminationEvents,
      TerminationStoreSnapshotV1 terminationStore) {
    this.accounts = Objects.requireNonNull(accounts, "accounts");
    this.fillPortfolio = Objects.requireNonNull(fillPortfolio, "fillPortfolio");
    this.companyLifecycle = Objects.requireNonNull(companyLifecycle, "companyLifecycle");
    this.terminationEvents = Objects.requireNonNull(terminationEvents, "terminationEvents");
    this.terminationStore = Objects.requireNonNull(terminationStore, "terminationStore");
    validateCrossOwnerState();
    this.stateHash = computeHash(this);
  }

  /**
   * 从完整跨 owner 快照建立按 lane 近期状态预算分区的 sealed 快照。
   *
   * @param snapshot 已通过完整闭包的运行时快照
   * @param retainedStatesPerLane 每个 lane 保留的近期完整市场状态数
   * @return 可直接恢复的 sealed 运行时快照
   */
  public static CoreSessionRuntimeSealedSnapshotV1 fromFull(
      CoreSessionRuntimeSnapshotV1 snapshot, int retainedStatesPerLane) {
    Objects.requireNonNull(snapshot, "snapshot");
    RuntimeAccountsPersistenceSnapshotV1 accounts =
        new RuntimeAccountsPersistenceSnapshotV1(
            snapshot.runtimeId(),
            snapshot.generationId(),
            snapshot.componentIds(),
            snapshot.compositionHash(),
            snapshot.reservationPolicy(),
            snapshot.positions(),
            snapshot.orders(),
            snapshot.ledger());
    return new CoreSessionRuntimeSealedSnapshotV1(
        accounts,
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(
            snapshot.fillPortfolio(), retainedStatesPerLane),
        snapshot.companyLifecycle(),
        snapshot.terminationEvents(),
        snapshot.terminationStore());
  }

  /** 返回按 lane 近期状态预算滚动重压缩的新快照，其他 owner 状态保持等值。 */
  public CoreSessionRuntimeSealedSnapshotV1 recompact(int retainedStatesPerLane) {
    return new CoreSessionRuntimeSealedSnapshotV1(
        accounts,
        fillPortfolio.recompact(retainedStatesPerLane),
        companyLifecycle,
        terminationEvents,
        terminationStore);
  }

  /** 返回账户身份、策略与账本域状态。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "RuntimeAccountsPersistenceSnapshotV1 is immutable.")
  public RuntimeAccountsPersistenceSnapshotV1 accounts() {
    return accounts;
  }

  /** 返回账户身份中的 runtime id。 */
  public String runtimeId() {
    return accounts.runtimeId();
  }

  /** 返回持久化代际。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "GenerationId is immutable.")
  public GenerationId generationId() {
    return accounts.generationId();
  }

  /** 返回按声明顺序排列的组件身份。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The component identity list is unmodifiable.")
  public List<String> componentIds() {
    return accounts.componentIds();
  }

  /** 返回原始运行时组合哈希。 */
  public String compositionHash() {
    return accounts.compositionHash();
  }

  /** 返回订单预占策略。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "OrderReservationPolicyV1 is immutable.")
  public OrderReservationPolicyV1 reservationPolicy() {
    return accounts.reservationPolicy();
  }

  /** 返回共享成交影响策略。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "FillImpactTransitionPolicyV1 is immutable.")
  public org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1
      impactTransitionPolicy() {
    return fillPortfolio.impactTransitionPolicy();
  }

  /** 返回完整账本快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "RuntimeLedgerSnapshotV1 is immutable.")
  public RuntimeLedgerSnapshotV1 ledger() {
    return accounts.ledger();
  }

  /** 返回持仓快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "RuntimePositionSnapshotV1 is immutable.")
  public RuntimePositionSnapshotV1 positions() {
    return accounts.positions();
  }

  /** 返回订单快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "RuntimeCashOrderSnapshotV1 is immutable.")
  public RuntimeCashOrderSnapshotV1 orders() {
    return accounts.orders();
  }

  /** 返回 sealed fill portfolio。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "RuntimeFillSealedPortfolioSnapshotV1 is immutable.")
  public RuntimeFillSealedPortfolioSnapshotV1 fillPortfolio() {
    return fillPortfolio;
  }

  /** 返回公司生命周期快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "CompanyLifecycleSnapshotV1 is immutable.")
  public CompanyLifecycleSnapshotV1 companyLifecycle() {
    return companyLifecycle;
  }

  /** 返回终止事件快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationEventSnapshotV1 is immutable.")
  public TerminationEventSnapshotV1 terminationEvents() {
    return terminationEvents;
  }

  /** 返回终止存储快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationStoreSnapshotV1 is immutable.")
  public TerminationStoreSnapshotV1 terminationStore() {
    return terminationStore;
  }

  /** 返回绑定全部 sealed 快照字段的规范摘要。 */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CoreSessionRuntimeSealedSnapshotV1)) {
      return false;
    }
    CoreSessionRuntimeSealedSnapshotV1 that = (CoreSessionRuntimeSealedSnapshotV1) other;
    return stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  private void validateCrossOwnerState() {
    GenerationId generationId = accounts.generationId();
    String expectedGeneration = generationId.value();
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry :
        fillPortfolio.markets().entrySet()) {
      RuntimeFillSealedSnapshotV1 lane = entry.getValue();
      FillStagedCommitMarketStateV1 initial = lane.initialMarketState();
      FillStagedCommitMarketStateV1 current = lane.currentMarketState();
      if (!expectedGeneration.equals(initial.snapshot().generationId())
          || !expectedGeneration.equals(current.snapshot().generationId())
          || !entry.getKey().equals(initial.snapshot().instrumentId())
          || !entry.getKey().equals(current.snapshot().instrumentId())) {
        throw new IllegalArgumentException(
            "sealed fill lane generation or instrument differs from runtime accounts");
      }
    }

    Map<String, LedgerTransaction> committedTransactions = indexTransactions(accounts.ledger());
    Map<String, FillStagedCommitRecordV1> retainedRecords = indexRetainedRecords(fillPortfolio);
    Map<String, org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1> archivedRecords =
        indexArchivedRecords(fillPortfolio);
    Set<String> orderFillIds = new TreeSet<String>();
    for (RuntimeOrderFillEvidenceV1 evidence : accounts.orders().fills()) {
      String fillId = evidence.command().fillId();
      if (!orderFillIds.add(fillId)) {
        throw new IllegalArgumentException("order snapshot contains duplicate fill evidence");
      }
      FillStagedCommitRecordV1 retained = retainedRecords.get(fillId);
      org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1 archived =
          archivedRecords.get(fillId);
      if (retained != null && archived != null) {
        throw new IllegalArgumentException("fill evidence overlaps retained and archived history");
      }
      if (retained != null) {
        validateRetainedFillEvidence(expectedGeneration, evidence, retained, committedTransactions);
      } else if (archived != null) {
        validateArchivedFillEvidence(expectedGeneration, evidence, archived, committedTransactions);
      } else {
        throw new IllegalArgumentException("order fill evidence has no fill history anchor");
      }
    }
    Set<String> fillHistoryIds = new TreeSet<String>(retainedRecords.keySet());
    fillHistoryIds.addAll(archivedRecords.keySet());
    if (!fillHistoryIds.equals(orderFillIds)) {
      throw new IllegalArgumentException("order fills and sealed fill history differ");
    }

    OrderReservationPolicyV1 reservationPolicy = accounts.reservationPolicy();
    for (ReservationV1 reservation : accounts.orders().reservations()) {
      if (!reservationPolicy.policyId().equals(reservation.riskPolicyId())
          || !reservationPolicy.policyHash().equals(reservation.riskPolicyHash())) {
        throw new IllegalArgumentException("order reservation policy differs from runtime policy");
      }
    }
    validateReservationLedgerClosure(committedTransactions);
    validatePositionChains(retainedRecords, archivedRecords, accounts.orders().fills());
    validateTerminationClosure(committedTransactions);
  }

  private static void validateRetainedFillEvidence(
      String expectedGeneration,
      RuntimeOrderFillEvidenceV1 evidence,
      FillStagedCommitRecordV1 record,
      Map<String, LedgerTransaction> committedTransactions) {
    if (!expectedGeneration.equals(record.generationId().value())
        || !evidence.transaction().equals(record.ledgerTransaction())
        || !evidence.command().accountId().equals(record.accountId())
        || !evidence.command().proposal().equals(record.proposal())
        || !evidence
            .transaction()
            .equals(
                committedTransactions.get(
                    record.accountId() + "\u0000" + record.ledgerTransaction().transactionId()))) {
      throw new IllegalArgumentException("order fill evidence does not close over fill/ledger");
    }
  }

  private static void validateArchivedFillEvidence(
      String expectedGeneration,
      RuntimeOrderFillEvidenceV1 evidence,
      org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1 seal,
      Map<String, LedgerTransaction> committedTransactions) {
    String accountId = evidence.command().accountId();
    String transactionId = evidence.transaction().transactionId();
    if (!expectedGeneration.equals(seal.generationId())
        || !accountId.equals(seal.accountId())
        || !seal.fillId().equals(evidence.command().fillId())
        || !transactionId.equals(seal.ledgerTransactionId())
        || !evidence
            .transaction()
            .equals(committedTransactions.get(accountId + "\u0000" + transactionId))) {
      throw new IllegalArgumentException(
          "order fill evidence does not close over archived seal and ledger");
    }
  }

  private static Map<String, LedgerTransaction> indexTransactions(
      RuntimeLedgerSnapshotV1 ledgerSnapshot) {
    Map<String, LedgerTransaction> result = new TreeMap<String, LedgerTransaction>();
    for (List<LedgerTransaction> transactions : ledgerSnapshot.transactionsByAccount().values()) {
      for (LedgerTransaction transaction : transactions) {
        String key = transaction.accountId() + "\u0000" + transaction.transactionId();
        if (result.put(key, transaction) != null) {
          throw new IllegalArgumentException("ledger snapshot contains duplicate transaction id");
        }
      }
    }
    return result;
  }

  private static Map<String, FillStagedCommitRecordV1> indexRetainedRecords(
      RuntimeFillSealedPortfolioSnapshotV1 portfolio) {
    Map<String, FillStagedCommitRecordV1> result = new TreeMap<String, FillStagedCommitRecordV1>();
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : portfolio.markets().entrySet()) {
      RuntimeFillSealedSnapshotV1 lane = entry.getValue();
      for (FillStagedCommitRecordV1 record : lane.retainedRecords()) {
        if (!entry.getKey().equals(record.intent().instrumentId())) {
          throw new IllegalArgumentException(
              "retained fill record instrument differs from its sealed lane");
        }
        if (result.put(record.fillId(), record) != null) {
          throw new IllegalArgumentException(
              "sealed fill portfolio contains duplicate retained fill id");
        }
      }
    }
    return result;
  }

  private static Map<String, org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1>
      indexArchivedRecords(RuntimeFillSealedPortfolioSnapshotV1 portfolio) {
    Map<String, org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1> result =
        new TreeMap<String, org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1>();
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : portfolio.markets().entrySet()) {
      for (org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1 seal :
          entry.getValue().archivedRecords().seals()) {
        if (!entry.getKey().equals(seal.instrumentId())) {
          throw new IllegalArgumentException(
              "archived fill seal instrument differs from its sealed lane");
        }
        if (result.put(seal.fillId(), seal) != null) {
          throw new IllegalArgumentException(
              "sealed fill portfolio contains duplicate archive fill id");
        }
      }
    }
    return result;
  }

  private void validateReservationLedgerClosure(
      Map<String, LedgerTransaction> committedTransactions) {
    Set<String> filledOrders = new TreeSet<String>();
    for (RuntimeOrderFillEvidenceV1 evidence : accounts.orders().fills()) {
      filledOrders.add(evidence.command().accountId() + "\u0000" + evidence.command().orderId());
    }
    for (ReservationV1 reservation : accounts.orders().reservations()) {
      if (reservation.kind() != ReservationKind.OPEN_CASH_BUY
          && reservation.kind() != ReservationKind.CLOSE_SHORT) {
        continue;
      }
      if (reservation.state() == ReservationState.QUARANTINED) {
        throw new IllegalArgumentException("quarantined reservation cannot be restored");
      }
      long amount = reservation.totalCashReservation().minorUnits();
      boolean reserved =
          hasReservationMovement(committedTransactions.values(), reservation, amount, true);
      String orderKey = reservation.accountId() + "\u0000" + reservation.orderId();
      boolean filled = filledOrders.contains(orderKey);
      if (!reserved
          || (reservation.state() == ReservationState.CONSUMED && !filled)
          || (reservation.state() == ReservationState.RELEASED
              && !filled
              && !hasReservationMovement(
                  committedTransactions.values(), reservation, amount, false))) {
        throw new IllegalArgumentException("cash reservation ledger closure is inconsistent");
      }
    }
  }

  private static boolean hasReservationMovement(
      Collection<LedgerTransaction> transactions,
      ReservationV1 reservation,
      long amount,
      boolean reserve) {
    for (LedgerTransaction transaction : transactions) {
      if (!transaction.accountId().equals(reservation.accountId())
          || transaction.kind() != LedgerTransactionKind.ORDER_RESERVATION) {
        continue;
      }
      if (reserve
          && !reservation.reservationId().equals(transaction.sourceEventId().orElse(null))) {
        continue;
      }
      Money reservedDelta = Money.zero();
      for (LedgerPosting posting : transaction.postings()) {
        if (posting.accountCode() != AccountCode.CASH_RESERVED_ORDER) {
          continue;
        }
        long delta =
            reserve
                ? posting.debit().minorUnits() - posting.credit().minorUnits()
                : posting.credit().minorUnits() - posting.debit().minorUnits();
        reservedDelta = reservedDelta.plus(Money.ofMinorUnits(delta));
      }
      if (reservedDelta.minorUnits() == amount) {
        return true;
      }
    }
    return false;
  }

  private void validatePositionChains(
      Map<String, FillStagedCommitRecordV1> retainedRecords,
      Map<String, org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1> archivedRecords,
      List<RuntimeOrderFillEvidenceV1> orderFills) {
    Map<String, List<RuntimeOrderFillEvidenceV1>> byAccount =
        new TreeMap<String, List<RuntimeOrderFillEvidenceV1>>();
    for (RuntimeOrderFillEvidenceV1 evidence : orderFills) {
      String accountId = evidence.command().accountId();
      List<RuntimeOrderFillEvidenceV1> accountFills = byAccount.get(accountId);
      if (accountFills == null) {
        accountFills = new ArrayList<RuntimeOrderFillEvidenceV1>();
        byAccount.put(accountId, accountFills);
      }
      accountFills.add(evidence);
    }
    if (!byAccount.keySet().equals(accounts.positions().accounts().keySet())) {
      throw new IllegalArgumentException("position account set differs from filled accounts");
    }
    for (Map.Entry<String, List<RuntimeOrderFillEvidenceV1>> entry : byAccount.entrySet()) {
      List<RuntimeOrderFillEvidenceV1> accountFills = entry.getValue();
      Collections.sort(accountFills, BY_LOT_VERSION);
      long expectedCommittedVersion = 0L;
      List<PositionLotV1> expectedLots = Collections.emptyList();
      RuntimeOrderFillEvidenceV1 last = null;
      for (RuntimeOrderFillEvidenceV1 evidence : accountFills) {
        String fillId = evidence.command().fillId();
        FillStagedCommitRecordV1 record = retainedRecords.get(fillId);
        if (record != null) {
          FillStagedCommitStage3EvidenceV1 stage3 = record.stage3Evidence().orElse(null);
          if (stage3 == null
              || !entry.getKey().equals(stage3.accountId())
              || stage3.committedLotVersion() != expectedCommittedVersion
              || !stage3.committedLots().equals(expectedLots)) {
            throw new IllegalArgumentException("fill position history chain is inconsistent");
          }
        } else if (!archivedRecords.containsKey(fillId)) {
          throw new IllegalArgumentException("order fill lacks a retained/archive position anchor");
        }
        if (evidence.resultingLotVersion() != expectedCommittedVersion + 1L) {
          throw new IllegalArgumentException(
              "fill position resulting version chain is inconsistent");
        }
        expectedCommittedVersion = evidence.resultingLotVersion();
        expectedLots = evidence.resultingLots();
        last = evidence;
      }
      RuntimePositionSnapshotV1.AccountPositionSnapshotV1 position =
          accounts.positions().accounts().get(entry.getKey());
      if (last == null
          || position == null
          || position.version() != last.resultingLotVersion()
          || !position.lots().equals(last.resultingLots())) {
        throw new IllegalArgumentException("position snapshot does not close over fill history");
      }
    }
  }

  private void validateTerminationClosure(Map<String, LedgerTransaction> committedTransactions) {
    Map<String, CompanyTerminationEventV1> events =
        new TreeMap<String, CompanyTerminationEventV1>();
    for (CompanyTerminationEventV1 event : terminationEvents.events()) {
      events.put(event.eventId(), event);
    }
    for (TerminationPriceRecordV1 record : terminationStore.priceRecords()) {
      CompanyTerminationEventV1 event = events.get(record.terminationEventId());
      if (event == null
          || !event.instrumentId().equals(record.instrumentId())
          || event.kind() != TerminationKindV1.STOCK_DELIST) {
        throw new IllegalArgumentException(
            "termination price record does not close over a committed event");
      }
    }
    for (TerminationLiquidityQuoteV1 quote : terminationStore.quotes()) {
      CompanyTerminationEventV1 event = events.get(quote.terminationEventId());
      if (event == null
          || !event.eventHash().equals(quote.terminationEventHash())
          || !event.instrumentId().equals(quote.instrumentId())) {
        throw new IllegalArgumentException(
            "termination quote does not close over a committed event");
      }
    }
    for (SettlementCashflowV1 cashflow : terminationStore.cashflows()) {
      LedgerTransaction transaction =
          committedTransactions.get(
              cashflow.accountId() + "\u0000" + cashflow.ledgerTransaction().transactionId());
      boolean authorityReceipt = isRustAuthorityTermination(cashflow);
      if ((!authorityReceipt && !cashflow.ledgerTransaction().equals(transaction))
          || (authorityReceipt
              && transaction != null
              && !cashflow.ledgerTransaction().equals(transaction))
          || (!authorityReceipt
              && !accounts.positions().accounts().containsKey(cashflow.accountId()))) {
        throw new IllegalArgumentException(
            "termination cashflow does not close over ledger and positions");
      }
    }
  }

  private static boolean isRustAuthorityTermination(SettlementCashflowV1 cashflow) {
    String identity = cashflow.terminationBatchIdentityHash();
    LedgerTransaction transaction = cashflow.ledgerTransaction();
    return transaction.transactionId().equals("term-tx-" + identity)
        && transaction.sourceEventId().orElse("").equals("term-receipt-" + identity)
        && transaction.terminationBatchIdentityHash().orElse("").equals(identity);
  }

  private static String computeHash(CoreSessionRuntimeSealedSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    fields.add(snapshot.accounts.runtimeId());
    fields.add(snapshot.accounts.generationId().value());
    fields.add(Integer.toString(snapshot.accounts.componentIds().size()));
    fields.addAll(snapshot.accounts.componentIds());
    fields.add(snapshot.accounts.compositionHash());
    fields.add(snapshot.accounts.reservationPolicy().policyHash());
    fields.add(snapshot.accounts.ledger().stateHash());
    fields.add(snapshot.accounts.positions().stateHash());
    fields.add(snapshot.accounts.orders().stateHash());
    fields.add(snapshot.fillPortfolio.stateHash());
    fields.add(snapshot.companyLifecycle.stateHash());
    fields.add(snapshot.terminationEvents.stateHash());
    fields.add(snapshot.terminationStore.stateHash());
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }
}
