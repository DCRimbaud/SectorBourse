// 权威现金账户的窄化只读快照，显式声明各字段的物化状态。
// 五个现金桶之和必须等于总现金，持仓按标的唯一，预留须为 HELD 且与观测代际一致，成交与流水标识唯一。
// 证据存在时其状态哈希必须与观测哈希一致；账本版本/哈希可显式物化，可提现金恒为不支持。
// 账本流水最多 40 条并按 tick/eventId 倒序；所有列表深拷贝为不可变。
// 内嵌 PositionV1/LotV1 校验带符号数量非零、批次归属与闭包一致性。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;

/** 窄化的权威账户读取视图，带显式的缺失字段物化状态。 */
public final class CashTradingAccountReadViewV1 {
  /** 由宿主复制给 Rust 的已提交市场与公司生命周期原始事实。 */
  public static final class LifecycleMarketContextV1 {
    private final String instrumentId;
    private final InstrumentStatus marketStatus;
    private final InstrumentAvailability marketAvailability;
    private final InstrumentLifecycle companyLifecycle;
    private final Boolean companyListed;

    /** 创建单个标的的市场与公司生命周期原始输入。 */
    public LifecycleMarketContextV1(
        String instrumentId,
        InstrumentStatus marketStatus,
        InstrumentAvailability marketAvailability,
        InstrumentLifecycle companyLifecycle,
        Boolean companyListed) {
      String normalizedInstrumentId = Objects.requireNonNull(instrumentId, "instrumentId").trim();
      if (normalizedInstrumentId.isEmpty()) {
        throw new IllegalArgumentException("instrumentId must not be blank");
      }
      if ((companyLifecycle == null) != (companyListed == null)) {
        throw new IllegalArgumentException("company lifecycle and listing presence must match");
      }
      this.instrumentId = normalizedInstrumentId;
      this.marketStatus = Objects.requireNonNull(marketStatus, "marketStatus");
      this.marketAvailability = Objects.requireNonNull(marketAvailability, "marketAvailability");
      this.companyLifecycle = companyLifecycle;
      this.companyListed = companyListed;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public InstrumentStatus marketStatus() {
      return marketStatus;
    }

    public InstrumentAvailability marketAvailability() {
      return marketAvailability;
    }

    public boolean companyPresent() {
      return companyLifecycle != null;
    }

    public InstrumentLifecycle companyLifecycle() {
      return companyLifecycle;
    }

    public Boolean companyListed() {
      return companyListed;
    }
  }

  private final CashTradingObservationV1 observation;
  private final String accountId;
  private final Money cash;
  private final Money cashFree;
  private final Money orderReserved;
  private final Money cashRestrictedShort;
  private final Money cashSettlementHoldback;
  private final Money cashPayableReserve;
  private final List<PositionV1> positions;
  private final List<ReservationV1> openReservations;
  private final List<FillV1> recentFills;
  private final List<AccountLedgerEventV1> recentLedgerEvents;
  private final RealizedPnlV1 realizedPnl;
  private final AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary;
  private final EvidenceV1 evidence;
  private final Long ledgerVersion;
  private final String ledgerHash;

  /** Rust 已计算的生命周期终止就绪结果，按标的唯一且稳定排序。 */
  private final Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses;

  /**
   * 创建一个已平仓账户读取视图。
   *
   * @param observation 权威观测
   * @param accountId 账户标识
   * @param cash 总现金
   * @param cashFree 可用现金
   * @param orderReserved 订单预留现金
   * @param positions 聚合持仓
   * @param realizedPnl 已实现盈亏投影
   * @throws NullPointerException 如果必需参数或条目为 {@code null}
   * @throws IllegalArgumentException 如果金额、持仓或现金不变量无效
   */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cash,
      Money cashFree,
      Money orderReserved,
      List<PositionV1> positions,
      RealizedPnlV1 realizedPnl) {
    this(
        observation,
        accountId,
        cashFree,
        orderReserved,
        Money.zero(),
        Money.zero(),
        Money.zero(),
        cash,
        positions,
        Collections.<ReservationV1>emptyList(),
        Collections.<FillV1>emptyList(),
        realizedPnl,
        null);
  }

  /**
   * 创建一个带规范证据的完整账户快照。
   *
   * @param observation 权威观测
   * @param accountId 账户标识
   * @param cashFree 可用现金桶
   * @param orderReserved 订单预留现金桶
   * @param cashRestrictedShort 受限做空现金桶
   * @param cashSettlementHoldback 结算扣留现金桶
   * @param cashPayableReserve 应付准备金现金桶
   * @param cash 全部五个桶的总现金
   * @param positions 物化的持仓与批次
   * @param openReservations 物化的持有预留
   * @param recentFills 物化的近期成交
   * @param realizedPnl 已实现盈亏投影
   * @param evidence 规范运行时快照证据
   * @throws NullPointerException 如果必需参数或条目为 {@code null}
   * @throws IllegalArgumentException 如果现金、标识或嵌套证据无效
   */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cashFree,
      Money orderReserved,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money cash,
      List<PositionV1> positions,
      List<ReservationV1> openReservations,
      List<FillV1> recentFills,
      RealizedPnlV1 realizedPnl,
      EvidenceV1 evidence) {
    this(
        observation,
        accountId,
        cashFree,
        orderReserved,
        cashRestrictedShort,
        cashSettlementHoldback,
        cashPayableReserve,
        cash,
        positions,
        openReservations,
        recentFills,
        realizedPnl,
        evidence,
        null,
        null);
  }

  /**
   * 创建一个带账本版本与哈希证据的完整账户快照。
   *
   * @param observation 权威观测
   * @param accountId 账户标识
   * @param cashFree 可用现金桶
   * @param orderReserved 订单预留现金桶
   * @param cashRestrictedShort 受限做空现金桶
   * @param cashSettlementHoldback 结算扣留现金桶
   * @param cashPayableReserve 应付准备金现金桶
   * @param cash 全部五个桶的总现金
   * @param positions 物化的持仓与批次
   * @param openReservations 物化的持有预留
   * @param recentFills 物化的近期成交
   * @param realizedPnl 已实现盈亏投影
   * @param evidence 规范运行时快照证据
   * @param ledgerVersion 可选已提交账本分区版本
   * @param ledgerHash 可选已提交账本分区哈希
   */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cashFree,
      Money orderReserved,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money cash,
      List<PositionV1> positions,
      List<ReservationV1> openReservations,
      List<FillV1> recentFills,
      RealizedPnlV1 realizedPnl,
      EvidenceV1 evidence,
      Long ledgerVersion,
      String ledgerHash) {
    this(
        observation,
        accountId,
        cashFree,
        orderReserved,
        cashRestrictedShort,
        cashSettlementHoldback,
        cashPayableReserve,
        cash,
        positions,
        openReservations,
        recentFills,
        realizedPnl,
        evidence,
        ledgerVersion,
        ledgerHash,
        Collections.<AccountLedgerEventV1>emptyList());
  }

  /**
   * 创建一个同时携带有界账本流水的完整账户快照。
   *
   * @param observation 权威观测
   * @param accountId 账户标识
   * @param cashFree 可用现金桶
   * @param orderReserved 订单预留现金桶
   * @param cashRestrictedShort 受限做空现金桶
   * @param cashSettlementHoldback 结算扣留现金桶
   * @param cashPayableReserve 应付准备金现金桶
   * @param cash 全部五个桶的总现金
   * @param positions 物化的持仓与批次
   * @param openReservations 物化的持有预留
   * @param recentFills 物化的近期成交
   * @param realizedPnl 已实现盈亏投影
   * @param evidence 规范运行时快照证据
   * @param ledgerVersion 可选已提交账本分区版本
   * @param ledgerHash 可选已提交账本分区哈希
   * @param recentLedgerEvents 按时间从新到旧排列的有界账本流水
   */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cashFree,
      Money orderReserved,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money cash,
      List<PositionV1> positions,
      List<ReservationV1> openReservations,
      List<FillV1> recentFills,
      RealizedPnlV1 realizedPnl,
      EvidenceV1 evidence,
      Long ledgerVersion,
      String ledgerHash,
      List<AccountLedgerEventV1> recentLedgerEvents) {
    this(
        observation,
        accountId,
        cashFree,
        orderReserved,
        cashRestrictedShort,
        cashSettlementHoldback,
        cashPayableReserve,
        cash,
        positions,
        openReservations,
        recentFills,
        realizedPnl,
        evidence,
        ledgerVersion,
        ledgerHash,
        recentLedgerEvents,
        AccountUnrealizedPnlReadViewV1.unavailable());
  }

  /**
   * 创建一个同时携带 Rust 已计算未实现盈亏摘要的完整账户快照。
   *
   * @param observation 权威观测
   * @param accountId 账户标识
   * @param cashFree 可用现金桶
   * @param orderReserved 订单预留现金桶
   * @param cashRestrictedShort 受限做空现金桶
   * @param cashSettlementHoldback 结算扣留现金桶
   * @param cashPayableReserve 应付准备金现金桶
   * @param cash 全部五个桶的总现金
   * @param positions 物化的持仓与批次
   * @param openReservations 物化的持有预留
   * @param recentFills 物化的近期成交
   * @param realizedPnl 已实现盈亏投影
   * @param evidence 规范运行时快照证据
   * @param ledgerVersion 可选已提交账本分区版本
   * @param ledgerHash 可选已提交账本分区哈希
   * @param recentLedgerEvents 按时间从新到旧排列的有界账本流水
   * @param unrealizedPnlSummary Rust 已计算未实现盈亏摘要
   */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cashFree,
      Money orderReserved,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money cash,
      List<PositionV1> positions,
      List<ReservationV1> openReservations,
      List<FillV1> recentFills,
      RealizedPnlV1 realizedPnl,
      EvidenceV1 evidence,
      Long ledgerVersion,
      String ledgerHash,
      List<AccountLedgerEventV1> recentLedgerEvents,
      AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary) {
    this(
        observation,
        accountId,
        cashFree,
        orderReserved,
        cashRestrictedShort,
        cashSettlementHoldback,
        cashPayableReserve,
        cash,
        positions,
        openReservations,
        recentFills,
        realizedPnl,
        evidence,
        ledgerVersion,
        ledgerHash,
        recentLedgerEvents,
        unrealizedPnlSummary,
        Collections.<CompanyLifecycleTerminalStatusReadViewV1>emptyList());
  }

  /** 创建同时携带 Rust 已计算生命周期终止就绪结果的完整账户快照。 */
  public CashTradingAccountReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      Money cashFree,
      Money orderReserved,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money cash,
      List<PositionV1> positions,
      List<ReservationV1> openReservations,
      List<FillV1> recentFills,
      RealizedPnlV1 realizedPnl,
      EvidenceV1 evidence,
      Long ledgerVersion,
      String ledgerHash,
      List<AccountLedgerEventV1> recentLedgerEvents,
      AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary,
      List<CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses) {
    this.observation = Objects.requireNonNull(observation, "observation");
    this.accountId = requireText(accountId, "accountId");
    this.cashFree = nonNegative(cashFree, "cashFree");
    this.orderReserved = nonNegative(orderReserved, "orderReserved");
    this.cashRestrictedShort = nonNegative(cashRestrictedShort, "cashRestrictedShort");
    this.cashSettlementHoldback = nonNegative(cashSettlementHoldback, "cashSettlementHoldback");
    this.cashPayableReserve = nonNegative(cashPayableReserve, "cashPayableReserve");
    this.cash = nonNegative(cash, "cash");
    Money expectedCash =
        cashFree
            .plus(orderReserved)
            .plus(cashRestrictedShort)
            .plus(cashSettlementHoldback)
            .plus(cashPayableReserve);
    if (!cash.equals(expectedCash)) {
      throw new IllegalArgumentException("cash must equal the five cash buckets");
    }
    Objects.requireNonNull(positions, "positions");
    List<PositionV1> copied = new ArrayList<PositionV1>(positions.size());
    TreeSet<String> instruments = new TreeSet<String>();
    for (PositionV1 position : positions) {
      PositionV1 checked = Objects.requireNonNull(position, "position");
      if (!instruments.add(checked.instrumentId())) {
        throw new IllegalArgumentException("positions must have unique instruments");
      }
      copied.add(checked);
    }
    this.positions = Collections.unmodifiableList(copied);
    this.openReservations = copyReservations(openReservations, accountId, observation);
    this.recentFills = copyFills(recentFills);
    this.recentLedgerEvents = copyLedgerEvents(recentLedgerEvents);
    this.realizedPnl = Objects.requireNonNull(realizedPnl, "realizedPnl");
    this.unrealizedPnlSummary =
        Objects.requireNonNull(unrealizedPnlSummary, "unrealizedPnlSummary");
    this.evidence = evidence;
    if ((ledgerVersion == null) != (ledgerHash == null)) {
      throw new IllegalArgumentException("ledger version and hash must be present together");
    }
    if (ledgerVersion != null && ledgerVersion.longValue() < 0L) {
      throw new IllegalArgumentException("ledgerVersion must be non-negative");
    }
    this.ledgerVersion = ledgerVersion;
    this.ledgerHash = ledgerHash == null ? null : requireLowercaseSha256(ledgerHash, "ledgerHash");
    if (evidence != null && !evidence.snapshotStateHash().equals(observation.stateHash())) {
      throw new IllegalArgumentException("account evidence state hash differs from observation");
    }
    Objects.requireNonNull(lifecycleTerminalStatuses, "lifecycleTerminalStatuses");
    TreeMap<String, CompanyLifecycleTerminalStatusReadViewV1> copiedLifecycle =
        new TreeMap<String, CompanyLifecycleTerminalStatusReadViewV1>();
    for (CompanyLifecycleTerminalStatusReadViewV1 status : lifecycleTerminalStatuses) {
      CompanyLifecycleTerminalStatusReadViewV1 checked =
          Objects.requireNonNull(status, "lifecycleTerminalStatus");
      if (copiedLifecycle.put(checked.instrumentId(), checked) != null) {
        throw new IllegalArgumentException("lifecycle terminal status instruments must be unique");
      }
    }
    this.lifecycleTerminalStatuses = Collections.unmodifiableMap(copiedLifecycle);
  }

  /**
   * 返回权威观测。
   *
   * @return 权威观测
   */
  public CashTradingObservationV1 observation() {
    return observation;
  }

  /**
   * 返回账户标识。
   *
   * @return 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回总现金。
   *
   * @return 总现金
   */
  public Money cash() {
    return cash;
  }

  /**
   * 返回可用现金。
   *
   * @return 可用现金
   */
  public Money cashFree() {
    return cashFree;
  }

  /**
   * 返回订单预留现金。
   *
   * @return 订单预留现金
   */
  public Money orderReserved() {
    return orderReserved;
  }

  /**
   * 返回受限做空现金。
   *
   * @return 受限做空现金桶
   */
  public Money cashRestrictedShort() {
    return cashRestrictedShort;
  }

  /**
   * 返回结算扣留现金。
   *
   * @return 结算扣留现金桶
   */
  public Money cashSettlementHoldback() {
    return cashSettlementHoldback;
  }

  /**
   * 返回应付准备金现金。
   *
   * @return 应付准备金现金桶
   */
  public Money cashPayableReserve() {
    return cashPayableReserve;
  }

  /**
   * 返回不可变的聚合持仓。
   *
   * @return 不可变的聚合持仓
   */
  public List<PositionV1> positions() {
    return positions;
  }

  /**
   * 返回物化的持有预留。
   *
   * @return 不可变的未平预留
   */
  public List<ReservationV1> openReservations() {
    return Collections.unmodifiableList(openReservations);
  }

  /**
   * 返回物化的近期成交。
   *
   * @return 不可变的近期成交
   */
  public List<FillV1> recentFills() {
    return Collections.unmodifiableList(recentFills);
  }

  /**
   * 返回按时间从新到旧排列的有界账本流水。
   *
   * @return 不可变账本流水
   */
  public List<AccountLedgerEventV1> recentLedgerEvents() {
    return Collections.unmodifiableList(recentLedgerEvents);
  }

  /**
   * 返回已实现盈亏证据。
   *
   * @return 已实现盈亏证据
   */
  public RealizedPnlV1 realizedPnl() {
    return realizedPnl;
  }

  /** 返回 Rust 已计算的逐工具估值与账户未实现盈亏摘要。 */
  public AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary() {
    return unrealizedPnlSummary;
  }

  /** 返回 Rust 已计算、按标的索引的生命周期终止就绪结果。 */
  public Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses() {
    return lifecycleTerminalStatuses;
  }

  /** 返回可选的已提交账本分区版本。 */
  public OptionalLong ledgerVersion() {
    return ledgerVersion == null
        ? OptionalLong.empty()
        : OptionalLong.of(ledgerVersion.longValue());
  }

  /** 返回可选的已提交账本分区哈希。 */
  public Optional<String> ledgerHash() {
    return Optional.ofNullable(ledgerHash);
  }

  /**
   * 返回账本版本的物化状态。
   *
   * @return 显式的账本版本物化状态
   */
  public CashTradingMaterializationV1 ledgerVersionStatus() {
    return ledgerVersion == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回账本哈希的物化状态。
   *
   * @return 显式的账本哈希物化状态
   */
  public CashTradingMaterializationV1 ledgerHashStatus() {
    return ledgerHash == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回单个持仓批次的物化状态。
   *
   * @return 显式的单个持仓批次物化状态
   */
  public CashTradingMaterializationV1 positionLotsStatus() {
    return evidence == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回可提现金的物化状态。
   *
   * @return 显式的可提现金物化状态
   */
  public CashTradingMaterializationV1 availableToWithdrawStatus() {
    return CashTradingMaterializationV1.UNSUPPORTED;
  }

  /**
   * 返回未平预留的物化状态。
   *
   * @return 显式的未平预留物化状态
   */
  public CashTradingMaterializationV1 openReservationsStatus() {
    return evidence == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回近期成交的物化状态。
   *
   * @return 显式的近期成交物化状态
   */
  public CashTradingMaterializationV1 recentFillsStatus() {
    return evidence == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回规范证据的物化状态。
   *
   * @return 显式的规范证据物化状态
   */
  public CashTradingMaterializationV1 evidenceStatus() {
    return evidence == null
        ? CashTradingMaterializationV1.NOT_MATERIALIZED
        : CashTradingMaterializationV1.MATERIALIZED;
  }

  /**
   * 返回规范运行时快照证据。
   *
   * @return 可选的规范证据
   */
  public Optional<EvidenceV1> evidence() {
    return Optional.ofNullable(evidence);
  }

  private static List<ReservationV1> copyReservations(
      List<ReservationV1> values, String accountId, CashTradingObservationV1 observation) {
    Objects.requireNonNull(values, "openReservations");
    Objects.requireNonNull(observation, "observation");
    List<ReservationV1> copied = new ArrayList<ReservationV1>(values.size());
    TreeSet<String> identities = new TreeSet<String>();
    for (ReservationV1 value : values) {
      ReservationV1 reservation = Objects.requireNonNull(value, "openReservation");
      if (!reservation.accountId().equals(accountId)
          || reservation.state() != ReservationState.HELD
          || !reservation.generationId().equals(observation.generationId())
          || !identities.add(reservation.reservationId())) {
        throw new IllegalArgumentException(
            "open reservations are not unique, held, or generation-fenced");
      }
      copied.add(reservation);
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<FillV1> copyFills(List<FillV1> values) {
    Objects.requireNonNull(values, "recentFills");
    List<FillV1> copied = new ArrayList<FillV1>(values.size());
    TreeSet<String> identities = new TreeSet<String>();
    for (FillV1 value : values) {
      FillV1 fill = Objects.requireNonNull(value, "recentFill");
      if (!identities.add(fill.fillId())) {
        throw new IllegalArgumentException("recent fill identities must be unique");
      }
      copied.add(fill);
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<AccountLedgerEventV1> copyLedgerEvents(List<AccountLedgerEventV1> values) {
    Objects.requireNonNull(values, "recentLedgerEvents");
    if (values.size() > 40) {
      throw new IllegalArgumentException("recent ledger events exceed the protocol limit");
    }
    List<AccountLedgerEventV1> copied = new ArrayList<AccountLedgerEventV1>(values.size());
    TreeSet<String> identities = new TreeSet<String>();
    AccountLedgerEventV1 previous = null;
    for (AccountLedgerEventV1 value : values) {
      AccountLedgerEventV1 event = Objects.requireNonNull(value, "recentLedgerEvent");
      if (!identities.add(event.eventId())) {
        throw new IllegalArgumentException("recent ledger event identities must be unique");
      }
      if (previous != null
          && (previous.gameDay() < event.gameDay()
              || (previous.gameDay() == event.gameDay()
                  && (previous.transactionTick() < event.transactionTick()
                      || (previous.transactionTick() == event.transactionTick()
                          && previous.eventId().compareTo(event.eventId()) <= 0))))) {
        throw new IllegalArgumentException("recent ledger events are not in stable reverse order");
      }
      copied.add(event);
      previous = event;
    }
    return Collections.unmodifiableList(copied);
  }

  /** 一行聚合持仓。 */
  public static final class PositionV1 {
    private final String instrumentId;
    private final long signedQuantityUnits;
    private final Money cost;
    private final long lotCount;
    private final List<LotV1> lots;

    /**
     * 创建一行聚合持仓。
     *
     * @param instrumentId 标的标识
     * @param quantity 正的聚合数量
     * @param cost 非负的持有成本
     * @param lotCount 正的贡献批次数
     * @throws NullPointerException 如果必需参数为 {@code null}
     * @throws IllegalArgumentException 如果数量、成本或批次数无效
     */
    public PositionV1(String instrumentId, Quantity quantity, Money cost, long lotCount) {
      this(
          instrumentId,
          Objects.requireNonNull(quantity, "quantity").units(),
          cost,
          lotCount,
          Collections.<LotV1>emptyList());
    }

    /**
     * 创建一个物化的带符号持仓。
     *
     * @param instrumentId 标的标识
     * @param signedQuantityUnits 带符号的聚合数量
     * @param cost 带符号的聚合持有成本
     * @param lotCount 正的贡献批次数
     * @param lots 物化的批次
     * @throws NullPointerException 如果必需参数或条目为 {@code null}
     * @throws IllegalArgumentException 如果数量、成本或批次闭包无效
     */
    public PositionV1(
        String instrumentId,
        long signedQuantityUnits,
        Money cost,
        long lotCount,
        List<LotV1> lots) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      if (signedQuantityUnits == 0L) {
        throw new IllegalArgumentException("signedQuantityUnits must be non-zero");
      }
      this.signedQuantityUnits = signedQuantityUnits;
      this.cost = Objects.requireNonNull(cost, "cost");
      if (lotCount <= 0L) {
        throw new IllegalArgumentException("lotCount must be positive");
      }
      this.lotCount = lotCount;
      Objects.requireNonNull(lots, "lots");
      List<LotV1> copied = new ArrayList<LotV1>(lots.size());
      long quantity = 0L;
      Money totalCost = Money.zero();
      TreeSet<String> lotIds = new TreeSet<String>();
      for (LotV1 value : lots) {
        LotV1 lot = Objects.requireNonNull(value, "lot");
        if (!lot.instrumentId().equals(instrumentId)) {
          throw new IllegalArgumentException("lot instrument differs from position");
        }
        if (!lotIds.add(lot.lotId())) {
          throw new IllegalArgumentException("lot identities must be unique");
        }
        quantity = Math.addExact(quantity, lot.signedQuantityUnits());
        totalCost = totalCost.plus(lot.signedCost());
        copied.add(lot);
      }
      if (!copied.isEmpty() && (quantity != signedQuantityUnits || !totalCost.equals(cost))) {
        throw new IllegalArgumentException("lots do not close against position totals");
      }
      if (!copied.isEmpty() && copied.size() != lotCount) {
        throw new IllegalArgumentException("lot count differs from materialized lots");
      }
      this.lots = Collections.unmodifiableList(copied);
    }

    /**
     * 返回标的标识。
     *
     * @return 标的标识
     */
    public String instrumentId() {
      return instrumentId;
    }

    /**
     * 返回聚合持有成本。
     *
     * @return 带符号的聚合持有成本
     */
    public Money cost() {
      return cost;
    }

    /**
     * 返回贡献批次数。
     *
     * @return 正的贡献批次数
     */
    public long lotCount() {
      return lotCount;
    }

    /**
     * 返回带符号的聚合数量。
     *
     * @return 带符号的聚合数量
     */
    public long signedQuantityUnits() {
      return signedQuantityUnits;
    }

    /**
     * 返回带符号的聚合持有成本。
     *
     * @return 带符号的聚合持有成本
     */
    public Money signedCost() {
      return cost;
    }

    /**
     * 返回物化的批次。
     *
     * @return 不可变的物化批次
     */
    public List<LotV1> lots() {
      return lots;
    }

    /**
     * 当聚合数量非负时返回聚合数量。
     *
     * @return 非负数量
     * @throws IllegalStateException 如果持仓为空头
     */
    public Quantity quantity() {
      if (signedQuantityUnits < 0L) {
        throw new IllegalStateException("short position requires signedQuantityUnits()");
      }
      return Quantity.ofUnits(signedQuantityUnits);
    }
  }

  /** 一个物化的持仓批次。 */
  public static final class LotV1 {
    private final String lotId;
    private final String instrumentId;
    private final long signedQuantityUnits;
    private final long openedTick;
    private final Money costPerUnit;
    private final String sourceFillId;

    /**
     * 创建一个物化批次。
     *
     * @param lotId 批次标识
     * @param instrumentId 标的标识
     * @param signedQuantityUnits 带符号的批次数量
     * @param openedTick 非负的开仓 tick
     * @param costPerUnit 非负的单位持有成本
     * @param sourceFillId 来源成交标识
     * @throws NullPointerException 如果必需参数为 {@code null}
     * @throws IllegalArgumentException 如果数量、tick 或成本无效
     */
    public LotV1(
        String lotId,
        String instrumentId,
        long signedQuantityUnits,
        long openedTick,
        Money costPerUnit,
        String sourceFillId) {
      this.lotId = requireText(lotId, "lotId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      if (signedQuantityUnits == 0L || openedTick < 0L) {
        throw new IllegalArgumentException("lot quantity or opened tick is invalid");
      }
      this.signedQuantityUnits = signedQuantityUnits;
      this.openedTick = openedTick;
      this.costPerUnit = nonNegative(costPerUnit, "costPerUnit");
      this.sourceFillId = requireText(sourceFillId, "sourceFillId");
    }

    /**
     * 返回批次标识。
     *
     * @return 批次标识
     */
    public String lotId() {
      return lotId;
    }

    /**
     * 返回标的标识。
     *
     * @return 标的标识
     */
    public String instrumentId() {
      return instrumentId;
    }

    /**
     * 返回带符号的批次数量。
     *
     * @return 带符号的批次数量
     */
    public long signedQuantityUnits() {
      return signedQuantityUnits;
    }

    /**
     * 返回开仓 tick。
     *
     * @return 非负的开仓 tick
     */
    public long openedTick() {
      return openedTick;
    }

    /**
     * 返回单位持有成本。
     *
     * @return 非负的单位持有成本
     */
    public Money costPerUnit() {
      return costPerUnit;
    }

    /**
     * 返回来源成交标识。
     *
     * @return 来源成交标识
     */
    public String sourceFillId() {
      return sourceFillId;
    }

    /**
     * 返回带符号的批次总成本。
     *
     * @return 带符号的批次总成本
     */
    public Money signedCost() {
      return Money.ofMinorUnits(Math.multiplyExact(costPerUnit.minorUnits(), signedQuantityUnits));
    }
  }

  /** 一个物化的近期成交。 */
  public static final class FillV1 {
    private final String fillId;
    private final String orderId;
    private final String instrumentId;
    private final OrderSide side;
    private final long gameDay;
    private final long transactionTick;
    private final Quantity quantity;
    private final Price fillPrice;
    private final Long feeMinorUnits;
    private final Long realizedPnlMinorUnits;
    private final FillPositionEffectV1 positionEffect;

    /**
     * 创建一个物化的近期成交。
     *
     * @param fillId 成交标识
     * @param orderId 订单标识
     * @param instrumentId 标的标识
     * @param side 现金方向
     * @param gameDay 非负的成交游戏日
     * @param transactionTick 非负的交易 tick
     * @param quantity 正的成交数量
     * @param fillPrice 正的成交价格
     * @throws NullPointerException 如果必需参数为 {@code null}
     * @throws IllegalArgumentException 如果标识、数量或价格无效
     */
    public FillV1(
        String fillId,
        String orderId,
        String instrumentId,
        OrderSide side,
        long gameDay,
        long transactionTick,
        Quantity quantity,
        Price fillPrice) {
      this(
          fillId,
          orderId,
          instrumentId,
          side,
          gameDay,
          transactionTick,
          quantity,
          fillPrice,
          null,
          null,
          FillPositionEffectV1.UNKNOWN);
    }

    /** 创建带费用、已实现盈亏和显式持仓效果的近期成交。 */
    public FillV1(
        String fillId,
        String orderId,
        String instrumentId,
        OrderSide side,
        long gameDay,
        long transactionTick,
        Quantity quantity,
        Price fillPrice,
        Long feeMinorUnits,
        Long realizedPnlMinorUnits,
        FillPositionEffectV1 positionEffect) {
      this.fillId = requireText(fillId, "fillId");
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      if (gameDay < 0L) {
        throw new IllegalArgumentException("gameDay must be non-negative");
      }
      this.gameDay = gameDay;
      if (transactionTick < 0L) {
        throw new IllegalArgumentException("transactionTick must be non-negative");
      }
      this.transactionTick = transactionTick;
      this.quantity = Objects.requireNonNull(quantity, "quantity");
      if (quantity.units() <= 0L) {
        throw new IllegalArgumentException("fill quantity must be positive");
      }
      this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
      if (fillPrice.raw() <= 0L) {
        throw new IllegalArgumentException("fill price must be positive");
      }
      if (feeMinorUnits != null && feeMinorUnits.longValue() < 0L) {
        throw new IllegalArgumentException("fill fee must be non-negative");
      }
      this.feeMinorUnits = feeMinorUnits;
      this.realizedPnlMinorUnits = realizedPnlMinorUnits;
      this.positionEffect = Objects.requireNonNull(positionEffect, "positionEffect");
    }

    /**
     * 返回成交标识。
     *
     * @return 成交标识
     */
    public String fillId() {
      return fillId;
    }

    /**
     * 返回订单标识。
     *
     * @return 订单标识
     */
    public String orderId() {
      return orderId;
    }

    /**
     * 返回标的标识。
     *
     * @return 标的标识
     */
    public String instrumentId() {
      return instrumentId;
    }

    /**
     * 返回现金方向。
     *
     * @return 现金方向
     */
    public OrderSide side() {
      return side;
    }

    /** 返回成交游戏日。 */
    public long gameDay() {
      return gameDay;
    }

    /**
     * 返回交易 tick。
     *
     * @return 非负的交易 tick
     */
    public long transactionTick() {
      return transactionTick;
    }

    /**
     * 返回成交数量。
     *
     * @return 正的成交数量
     */
    public Quantity quantity() {
      return quantity;
    }

    /**
     * 返回成交价格。
     *
     * @return 正的成交价格
     */
    public Price fillPrice() {
      return fillPrice;
    }

    /** 返回可选费用。 */
    public OptionalLong feeMinorUnits() {
      return feeMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(feeMinorUnits.longValue());
    }

    /** 返回可选已实现盈亏。 */
    public OptionalLong realizedPnlMinorUnits() {
      return realizedPnlMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(realizedPnlMinorUnits.longValue());
    }

    /** 返回显式开平仓效果；旧来源为 UNKNOWN。 */
    public FillPositionEffectV1 positionEffect() {
      return positionEffect;
    }
  }

  /** committed 账户视图的轻量状态哈希证据。 */
  public static final class EvidenceV1 {
    private final String source;
    private final String snapshotStateHash;

    /**
     * 创建轻量状态哈希证据。
     *
     * @param source 证据来源标识
     * @param snapshotStateHash 快照覆盖的状态哈希
     * @throws NullPointerException 如果必需参数为 {@code null}
     * @throws IllegalArgumentException 如果来源或哈希无效
     */
    public EvidenceV1(String source, String snapshotStateHash) {
      this.source = requireText(source, "source");
      this.snapshotStateHash = requireLowercaseSha256(snapshotStateHash, "snapshotStateHash");
    }

    /**
     * 返回证据来源。
     *
     * @return 证据来源
     */
    public String source() {
      return source;
    }

    /**
     * 返回快照状态哈希。
     *
     * @return 快照状态哈希
     */
    public String snapshotStateHash() {
      return snapshotStateHash;
    }
  }

  /** 一个已实现盈亏读取结果。 */
  public static final class RealizedPnlV1 {
    private final Long valueMinorUnits;
    private final String source;
    private final String unavailableReason;

    private RealizedPnlV1(Long valueMinorUnits, String source, String unavailableReason) {
      this.source = requireText(source, "source");
      this.valueMinorUnits = valueMinorUnits;
      this.unavailableReason = unavailableReason;
      if ((valueMinorUnits == null) == (unavailableReason == null)) {
        throw new IllegalArgumentException(
            "realized PnL requires exactly one value or unavailable reason");
      }
    }

    /**
     * 创建一个可用的已实现盈亏结果。
     *
     * @param valueMinorUnits 已实现金额
     * @param source 证据来源
     * @return 可用结果
     */
    public static RealizedPnlV1 available(long valueMinorUnits, String source) {
      return new RealizedPnlV1(Long.valueOf(valueMinorUnits), source, null);
    }

    /**
     * 创建一个不可用的已实现盈亏结果。
     *
     * @param source 证据来源
     * @param reason 稳定的不可用原因
     * @return 不可用结果
     */
    public static RealizedPnlV1 unavailable(String source, String reason) {
      return new RealizedPnlV1(null, source, requireText(reason, "reason"));
    }

    /**
     * 返回值是否可用。
     *
     * @return 当已实现金额存在时为 {@code true}
     */
    public boolean available() {
      return valueMinorUnits != null;
    }

    /**
     * 当可用时返回已实现金额。
     *
     * @return 可选的已实现金额
     */
    public OptionalLong valueMinorUnits() {
      return valueMinorUnits == null
          ? OptionalLong.empty()
          : OptionalLong.of(valueMinorUnits.longValue());
    }

    /**
     * 返回证据来源。
     *
     * @return 非空的证据来源
     */
    public String source() {
      return source;
    }

    /**
     * 当适用时返回不可用原因。
     *
     * @return 可选的不可用原因
     */
    public Optional<String> unavailableReason() {
      return Optional.ofNullable(unavailableReason);
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  private static String requireLowercaseSha256(String value, String label) {
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hex characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label + " must contain 64 lower-case hex characters");
      }
    }
    return value;
  }
}
