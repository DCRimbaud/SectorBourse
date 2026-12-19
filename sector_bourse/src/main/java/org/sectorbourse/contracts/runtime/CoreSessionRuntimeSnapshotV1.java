// 一次完整现金交易会话运行时的不可变跨所有者状态快照。
// 绑定运行时标识、代际、组件标识与组合哈希、成交影响与现金预留两个受信任策略，以及账本、持仓、订单、成交组合、公司生命周期与终止结算快照。
// 不变量：跨所有者引用与策略标识必须一致，子所有者哈希按原样保留，状态哈希域为 SECTOR_BOURSE_CORE_SESSION_RUNTIME_SNAPSHOT_V1。
// 恢复时必须仅安装此完整候选快照，绝不重放领域命令。
// 提供多个重载构造器以兼容单通道成交、公司状态与终止存储的渐进扩展。

package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;

/**
 * 针对一次完整现金交易会话运行时的不可变跨所有者状态快照。
 *
 * <p>该快照绑定运行时标识、两个受信任策略、所有已提交的账本 交易、持仓批次、现金订单状态以及成交市场/日志记录。子所有者 哈希按原样保留；恢复时必须仅安装此完整候选快照，绝不重放 领域命令。
 */
public final class CoreSessionRuntimeSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_CORE_SESSION_RUNTIME_SNAPSHOT_V1";
  private static final Comparator<RuntimeOrderFillEvidenceV1> BY_LOT_VERSION =
      new Comparator<RuntimeOrderFillEvidenceV1>() {
        @Override
        public int compare(RuntimeOrderFillEvidenceV1 left, RuntimeOrderFillEvidenceV1 right) {
          return Long.compare(left.resultingLotVersion(), right.resultingLotVersion());
        }
      };

  private final String runtimeId;
  private final GenerationId generationId;
  private final List<String> componentIds;
  private final String compositionHash;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final OrderReservationPolicyV1 reservationPolicy;
  private final RuntimeLedgerSnapshotV1 ledger;
  private final RuntimePositionSnapshotV1 positions;
  private final RuntimeCashOrderSnapshotV1 orders;
  private final RuntimeFillPortfolioSnapshotV1 fillPortfolio;
  private final CompanyLifecycleSnapshotV1 companyLifecycle;
  private final TerminationEventSnapshotV1 terminationEvents;
  private final TerminationStoreSnapshotV1 terminationStore;
  private final String stateHash;

  /**
   * 创建一个完整的跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fills 完整成交运行时快照
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果跨所有者引用或策略标识不一致
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillSnapshotV1 fills) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        singletonPortfolio(fills),
        CompanyLifecycleSnapshotV1.empty(),
        TerminationEventSnapshotV1.empty());
  }

  /**
   * 创建一个带单条成交通道和公司状态的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fills 完整成交运行时快照
   * @param companyLifecycle 完整公司生命周期快照
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillSnapshotV1 fills,
      CompanyLifecycleSnapshotV1 companyLifecycle) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        singletonPortfolio(fills),
        companyLifecycle,
        TerminationEventSnapshotV1.empty());
  }

  /**
   * 创建一个带单通道结算状态的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fills 完整成交运行时快照
   * @param companyLifecycle 完整公司生命周期快照
   * @param terminationEvents 完整终止事件快照
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillSnapshotV1 fills,
      CompanyLifecycleSnapshotV1 companyLifecycle,
      TerminationEventSnapshotV1 terminationEvents) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        singletonPortfolio(fills),
        companyLifecycle,
        terminationEvents);
  }

  /**
   * 创建一个带多标的成交组合的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fillPortfolio 完整确定性成交组合
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果跨所有者引用或策略标识不一致
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillPortfolioSnapshotV1 fillPortfolio) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        fillPortfolio,
        CompanyLifecycleSnapshotV1.empty(),
        TerminationEventSnapshotV1.empty());
  }

  /**
   * 创建一个带公司生命周期状态的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fillPortfolio 完整确定性成交组合
   * @param companyLifecycle 完整公司生命周期快照
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果跨所有者引用或标识不一致
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillPortfolioSnapshotV1 fillPortfolio,
      CompanyLifecycleSnapshotV1 companyLifecycle) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        fillPortfolio,
        companyLifecycle,
        TerminationEventSnapshotV1.empty());
  }

  /**
   * 创建一个带组合结算状态的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fillPortfolio 完整确定性成交组合
   * @param companyLifecycle 完整公司生命周期快照
   * @param terminationEvents 完整终止事件快照
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果跨所有者引用或标识不一致
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillPortfolioSnapshotV1 fillPortfolio,
      CompanyLifecycleSnapshotV1 companyLifecycle,
      TerminationEventSnapshotV1 terminationEvents) {
    this(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        fillPortfolio,
        companyLifecycle,
        terminationEvents,
        TerminationStoreSnapshotV1.empty());
  }

  /**
   * 创建一个带组合结算状态的完整跨所有者运行时快照。
   *
   * @param runtimeId 运行时标识
   * @param generationId 持久化代际
   * @param componentIds 按声明顺序排列的组件标识
   * @param compositionHash 规范运行时组合哈希
   * @param impactTransitionPolicy 精确成交影响策略
   * @param reservationPolicy 精确现金预留策略
   * @param ledger 完整账本快照
   * @param positions 完整持仓快照
   * @param orders 完整现金订单快照
   * @param fillPortfolio 完整确定性成交组合
   * @param companyLifecycle 完整公司生命周期快照
   * @param terminationEvents 完整终止事件快照
   * @param terminationStore 完整终止存储快照
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果跨所有者引用或标识不一致
   */
  public CoreSessionRuntimeSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimeLedgerSnapshotV1 ledger,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeFillPortfolioSnapshotV1 fillPortfolio,
      CompanyLifecycleSnapshotV1 companyLifecycle,
      TerminationEventSnapshotV1 terminationEvents,
      TerminationStoreSnapshotV1 terminationStore) {
    this.runtimeId = RuntimeSnapshotText.requireIdentifier(runtimeId, "runtimeId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(componentIds, "componentIds");
    if (componentIds.isEmpty()) {
      throw new IllegalArgumentException("componentIds must not be empty");
    }
    List<String> copiedComponents = new ArrayList<String>(componentIds.size());
    Set<String> uniqueComponents = new TreeSet<String>();
    for (String componentId : componentIds) {
      String validated = RuntimeSnapshotText.requireIdentifier(componentId, "componentId", 192);
      if (!uniqueComponents.add(validated)) {
        throw new IllegalArgumentException("componentIds must not contain duplicates");
      }
      copiedComponents.add(validated);
    }
    this.componentIds = Collections.unmodifiableList(copiedComponents);
    this.compositionHash = RuntimeSnapshotText.requireSha256(compositionHash, "compositionHash");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    this.reservationPolicy = Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.positions = Objects.requireNonNull(positions, "positions");
    this.orders = Objects.requireNonNull(orders, "orders");
    this.fillPortfolio = Objects.requireNonNull(fillPortfolio, "fillPortfolio");
    this.companyLifecycle = Objects.requireNonNull(companyLifecycle, "companyLifecycle");
    this.terminationEvents = Objects.requireNonNull(terminationEvents, "terminationEvents");
    this.terminationStore = Objects.requireNonNull(terminationStore, "terminationStore");
    validateCrossOwnerState();
    this.stateHash = computeHash(this);
  }

  /**
   * 返回运行时标识。
   *
   * @return 可见 ASCII 运行时 ID
   */
  public String runtimeId() {
    return runtimeId;
  }

  /**
   * 返回持久化代际。
   *
   * @return 代际标识
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "GenerationId is immutable.")
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 按运行时声明顺序返回组件标识。
   *
   * @return 不可变组件标识列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and contains immutable identifiers.")
  public List<String> componentIds() {
    return componentIds;
  }

  /**
   * 返回规范运行时组合哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String compositionHash() {
    return compositionHash;
  }

  /**
   * 返回成交影响策略。
   *
   * @return 不可变策略
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The policy is immutable.")
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  /**
   * 返回现金预留策略。
   *
   * @return 不可变策略
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The policy is immutable.")
  public OrderReservationPolicyV1 reservationPolicy() {
    return reservationPolicy;
  }

  /**
   * 返回完整的账本所有者快照。
   *
   * @return 不可变账本快照
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The ledger snapshot is immutable.")
  public RuntimeLedgerSnapshotV1 ledger() {
    return ledger;
  }

  /**
   * 返回完整的持仓所有者快照。
   *
   * @return 不可变持仓快照
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The position snapshot is immutable.")
  public RuntimePositionSnapshotV1 positions() {
    return positions;
  }

  /**
   * 返回完整的现金订单所有者快照。
   *
   * @return 不可变现金订单快照
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The order snapshot is immutable.")
  public RuntimeCashOrderSnapshotV1 orders() {
    return orders;
  }

  /**
   * 返回完整的成交运行时快照。
   *
   * @return 不可变成交快照
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The fill snapshot is immutable.")
  public RuntimeFillSnapshotV1 fills() {
    return fillPortfolio.primary();
  }

  /**
   * 返回完整的确定性成交组合。
   *
   * @return 不可变成交组合快照
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The fill portfolio snapshot is immutable.")
  public RuntimeFillPortfolioSnapshotV1 fillPortfolio() {
    return fillPortfolio;
  }

  /**
   * 返回完整的已提交公司生命周期快照。
   *
   * @return 不可变公司生命周期快照
   */
  public CompanyLifecycleSnapshotV1 companyLifecycle() {
    return companyLifecycle;
  }

  /**
   * 返回已提交的终止事件快照。
   *
   * @return 不可变终止事件快照
   */
  public TerminationEventSnapshotV1 terminationEvents() {
    return terminationEvents;
  }

  /**
   * 返回完整的已提交终止存储快照。
   *
   * @return 不可变终止存储快照
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationStoreSnapshotV1 is immutable.")
  public TerminationStoreSnapshotV1 terminationStore() {
    return terminationStore;
  }

  /**
   * 返回规范的跨所有者摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CoreSessionRuntimeSnapshotV1)) {
      return false;
    }
    CoreSessionRuntimeSnapshotV1 that = (CoreSessionRuntimeSnapshotV1) other;
    return runtimeId.equals(that.runtimeId)
        && generationId.equals(that.generationId)
        && componentIds.equals(that.componentIds)
        && compositionHash.equals(that.compositionHash)
        && impactTransitionPolicy.equals(that.impactTransitionPolicy)
        && reservationPolicy.equals(that.reservationPolicy)
        && ledger.equals(that.ledger)
        && positions.equals(that.positions)
        && orders.equals(that.orders)
        && fillPortfolio.equals(that.fillPortfolio)
        && companyLifecycle.equals(that.companyLifecycle)
        && terminationEvents.equals(that.terminationEvents)
        && terminationStore.equals(that.terminationStore)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        runtimeId,
        generationId,
        componentIds,
        compositionHash,
        impactTransitionPolicy,
        reservationPolicy,
        ledger,
        positions,
        orders,
        fillPortfolio,
        companyLifecycle,
        terminationEvents,
        terminationStore,
        stateHash);
  }

  private void validateCrossOwnerState() {
    if (!impactTransitionPolicy.equals(fillPortfolio.impactTransitionPolicy())) {
      throw new IllegalArgumentException("impact policy differs from fill portfolio");
    }
    String expectedGeneration = generationId.value();
    for (RuntimeFillSnapshotV1 fills : fillPortfolio.markets().values()) {
      if (!expectedGeneration.equals(fills.marketHistory().get(0).snapshot().generationId())) {
        throw new IllegalArgumentException(
            "fill history generation differs from runtime generation");
      }
    }
    Map<String, LedgerTransaction> committedTransactions = indexTransactions(ledger);
    Map<String, FillStagedCommitRecordV1> fillRecords = indexFillRecords(fillPortfolio);
    for (RuntimeOrderFillEvidenceV1 evidence : orders.fills()) {
      String fillId = evidence.command().fillId();
      FillStagedCommitRecordV1 record = fillRecords.get(fillId);
      if (record == null
          || !expectedGeneration.equals(record.generationId().value())
          || !evidence.transaction().equals(record.ledgerTransaction())
          || !evidence.command().accountId().equals(record.accountId())
          || !evidence.command().proposal().equals(record.proposal())
          || !evidence
              .transaction()
              .equals(
                  committedTransactions.get(
                      record.accountId()
                          + "\u0000"
                          + record.ledgerTransaction().transactionId()))) {
        throw new IllegalArgumentException("order fill evidence does not close over fill/ledger");
      }
    }
    if (fillRecords.size() != orders.fills().size()) {
      throw new IllegalArgumentException("order fills and fill journal records differ");
    }
    for (ReservationV1 reservation : orders.reservations()) {
      if (!reservationPolicy.policyId().equals(reservation.riskPolicyId())
          || !reservationPolicy.policyHash().equals(reservation.riskPolicyHash())) {
        throw new IllegalArgumentException("order reservation policy differs from runtime policy");
      }
    }
    validateReservationLedgerClosure(committedTransactions);
    validatePositionChains(fillRecords, orders.fills());
    validateTerminationClosure(committedTransactions);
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

  private static Map<String, FillStagedCommitRecordV1> indexFillRecords(
      RuntimeFillPortfolioSnapshotV1 portfolio) {
    Map<String, FillStagedCommitRecordV1> result = new TreeMap<String, FillStagedCommitRecordV1>();
    for (RuntimeFillSnapshotV1 fills : portfolio.markets().values()) {
      for (FillStagedCommitRecordV1 record : fills.records()) {
        if (result.put(record.fillId(), record) != null) {
          throw new IllegalArgumentException(
              "fill portfolio contains duplicate fill id across instruments");
        }
      }
    }
    return result;
  }

  /** 针对匹配的已提交账本交易校验现金买入预留。 */
  private void validateReservationLedgerClosure(
      Map<String, LedgerTransaction> committedTransactions) {
    Map<String, RuntimeOrderFillEvidenceV1> fillByOrder =
        new TreeMap<String, RuntimeOrderFillEvidenceV1>();
    for (RuntimeOrderFillEvidenceV1 evidence : orders.fills()) {
      String key = evidence.command().accountId() + "\u0000" + evidence.command().orderId();
      if (fillByOrder.put(key, evidence) != null) {
        throw new IllegalArgumentException("multiple fills reference one order");
      }
    }
    for (ReservationV1 reservation : orders.reservations()) {
      if (reservation.kind() != org.sectorbourse.contracts.order.ReservationKind.OPEN_CASH_BUY
          && reservation.kind() != org.sectorbourse.contracts.order.ReservationKind.CLOSE_SHORT) {
        continue;
      }
      if (reservation.state() == org.sectorbourse.contracts.order.ReservationState.QUARANTINED) {
        throw new IllegalArgumentException("quarantined reservation cannot be restored");
      }
      long amount = reservation.totalCashReservation().minorUnits();
      boolean reserved =
          hasReservationMovement(committedTransactions.values(), reservation, amount, true);
      String orderKey = reservation.accountId() + "\u0000" + reservation.orderId();
      boolean filled = fillByOrder.containsKey(orderKey);
      if (!reserved
          || (reservation.state() == org.sectorbourse.contracts.order.ReservationState.CONSUMED
              && !filled)
          || (reservation.state() == org.sectorbourse.contracts.order.ReservationState.RELEASED
              && !filled
              && !hasReservationMovement(
                  committedTransactions.values(), reservation, amount, false))) {
        throw new IllegalArgumentException("cash reservation ledger closure is inconsistent");
      }
    }
  }

  /** 为某个账户查找一条匹配的预留借记或释放贷记。 */
  private static boolean hasReservationMovement(
      java.util.Collection<LedgerTransaction> transactions,
      ReservationV1 reservation,
      long amount,
      boolean reserve) {
    for (LedgerTransaction transaction : transactions) {
      if (!transaction.accountId().equals(reservation.accountId())
          || transaction.kind()
              != org.sectorbourse.contracts.ledger.LedgerTransactionKind.ORDER_RESERVATION) {
        continue;
      }
      if (reserve
          && !reservation.reservationId().equals(transaction.sourceEventId().orElse(null))) {
        continue;
      }
      Money reservedDelta = Money.zero();
      for (org.sectorbourse.contracts.ledger.LedgerPosting posting : transaction.postings()) {
        if (posting.accountCode()
            != org.sectorbourse.contracts.ledger.AccountCode.CASH_RESERVED_ORDER) {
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
      Map<String, FillStagedCommitRecordV1> fillRecords,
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
    if (!byAccount.keySet().equals(positions.accounts().keySet())) {
      throw new IllegalArgumentException("position account set differs from filled accounts");
    }
    for (Map.Entry<String, List<RuntimeOrderFillEvidenceV1>> entry : byAccount.entrySet()) {
      List<RuntimeOrderFillEvidenceV1> accountFills = entry.getValue();
      Collections.sort(accountFills, BY_LOT_VERSION);
      long expectedCommittedVersion = 0L;
      List<org.sectorbourse.contracts.account.PositionLotV1> expectedLots = Collections.emptyList();
      RuntimeOrderFillEvidenceV1 last = null;
      for (RuntimeOrderFillEvidenceV1 evidence : accountFills) {
        FillStagedCommitRecordV1 record = fillRecords.get(evidence.command().fillId());
        FillStagedCommitStage3EvidenceV1 stage3 = record.stage3Evidence().orElse(null);
        if (stage3 == null
            || !entry.getKey().equals(stage3.accountId())
            || stage3.committedLotVersion() != expectedCommittedVersion
            || !stage3.committedLots().equals(expectedLots)
            || evidence.resultingLotVersion() != expectedCommittedVersion + 1L) {
          throw new IllegalArgumentException("fill position history chain is inconsistent");
        }
        expectedCommittedVersion = evidence.resultingLotVersion();
        expectedLots = evidence.resultingLots();
        last = evidence;
      }
      AccountPositionSnapshotV1 position = positions.accounts().get(entry.getKey());
      if (last == null
          || position == null
          || position.version() != last.resultingLotVersion()
          || !position.lots().equals(last.resultingLots())) {
        throw new IllegalArgumentException("position snapshot does not close over fill history");
      }
    }
  }

  /** 校验每个终止对象在事件、账本和持仓上均已闭合。 */
  private void validateTerminationClosure(Map<String, LedgerTransaction> committedTransactions) {
    Map<String, org.sectorbourse.contracts.settlement.CompanyTerminationEventV1> events =
        new TreeMap<String, org.sectorbourse.contracts.settlement.CompanyTerminationEventV1>();
    for (org.sectorbourse.contracts.settlement.CompanyTerminationEventV1 event :
        terminationEvents.events()) {
      events.put(event.eventId(), event);
    }
    for (org.sectorbourse.contracts.settlement.TerminationPriceRecordV1 record :
        terminationStore.priceRecords()) {
      org.sectorbourse.contracts.settlement.CompanyTerminationEventV1 event =
          events.get(record.terminationEventId());
      if (event == null
          || !event.instrumentId().equals(record.instrumentId())
          || event.kind() != org.sectorbourse.contracts.settlement.TerminationKindV1.STOCK_DELIST) {
        throw new IllegalArgumentException(
            "termination price record does not close over a committed event");
      }
    }
    for (org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1 quote :
        terminationStore.quotes()) {
      org.sectorbourse.contracts.settlement.CompanyTerminationEventV1 event =
          events.get(quote.terminationEventId());
      if (event == null
          || !event.eventHash().equals(quote.terminationEventHash())
          || !event.instrumentId().equals(quote.instrumentId())) {
        throw new IllegalArgumentException(
            "termination quote does not close over a committed event");
      }
    }
    for (org.sectorbourse.contracts.settlement.SettlementCashflowV1 cashflow :
        terminationStore.cashflows()) {
      LedgerTransaction transaction =
          committedTransactions.get(
              cashflow.accountId() + "\u0000" + cashflow.ledgerTransaction().transactionId());
      boolean authorityReceipt = isRustAuthorityTermination(cashflow);
      if ((!authorityReceipt && !cashflow.ledgerTransaction().equals(transaction))
          || (authorityReceipt
              && transaction != null
              && !cashflow.ledgerTransaction().equals(transaction))
          || (!authorityReceipt && !positions.accounts().containsKey(cashflow.accountId()))) {
        throw new IllegalArgumentException(
            "termination cashflow does not close over ledger and positions");
      }
    }
  }

  /**
   * 判断现金流是否为 Rust authority receipt 的 Java audit 投影。
   *
   * <p>该投影的账户账本和持仓权威位于 Rust HISTORY，不能要求它同时存在于 Java ledger/positions。嵌入的规范交易、终止身份和来源事件 必须自身闭合；若
   * Java ledger 恰好也有同一交易，则仍要求逐字段一致，禁止出现两份不同事实。
   */
  private static boolean isRustAuthorityTermination(
      org.sectorbourse.contracts.settlement.SettlementCashflowV1 cashflow) {
    String identity = cashflow.terminationBatchIdentityHash();
    LedgerTransaction transaction = cashflow.ledgerTransaction();
    return transaction.transactionId().equals("term-tx-" + identity)
        && transaction.sourceEventId().orElse("").equals("term-receipt-" + identity)
        && transaction.terminationBatchIdentityHash().orElse("").equals(identity);
  }

  private static String computeHash(CoreSessionRuntimeSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    fields.add(snapshot.runtimeId);
    fields.add(snapshot.generationId.value());
    fields.add(Integer.toString(snapshot.componentIds.size()));
    fields.addAll(snapshot.componentIds);
    fields.add(snapshot.compositionHash);
    fields.add(snapshot.impactTransitionPolicy.policyHash());
    fields.add(snapshot.reservationPolicy.policyHash());
    fields.add(snapshot.ledger.stateHash());
    fields.add(snapshot.positions.stateHash());
    fields.add(snapshot.orders.stateHash());
    if (snapshot.fillPortfolio.instrumentIds().size() == 1) {
      fields.add(snapshot.fillPortfolio.primary().stateHash());
    } else {
      fields.add("fill-portfolio");
      fields.add(snapshot.fillPortfolio.stateHash());
    }
    fields.add(snapshot.companyLifecycle.stateHash());
    fields.add(snapshot.terminationEvents.stateHash());
    fields.add(snapshot.terminationStore.stateHash());
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static RuntimeFillPortfolioSnapshotV1 singletonPortfolio(RuntimeFillSnapshotV1 fills) {
    Objects.requireNonNull(fills, "fills");
    String instrumentId = fills.marketHistory().get(0).snapshot().instrumentId();
    return new RuntimeFillPortfolioSnapshotV1(
        instrumentId, Collections.singletonMap(instrumentId, fills));
  }
}
