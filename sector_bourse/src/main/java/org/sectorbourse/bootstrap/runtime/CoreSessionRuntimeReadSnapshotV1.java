/*
 * 职责：在同一提交读窗口内组合 runtime 身份、账户、lot、订单、市场、成交、账本流水和风险证据。
 * 边界：全部跨对象身份必须一致；返回不可变只读快照，不修改或推进 runtime，高频全市场视图只保留迷你图所需历史。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;

/**
 * 现金交易运行时账户的一致性不可变读快照。
 *
 * <p>运行时在共享变更屏障内捕获该对象，因此账户、持仓、活动订单和市场状态来自同一已提交读窗口； 对象不暴露修改或持久化 API。
 */
public final class CoreSessionRuntimeReadSnapshotV1 {
  /** 单终端图保留的最大已提交 clean-mark 数量。 */
  public static final int MAX_RECENT_CLEAN_MARKS = 120;

  /** 高频全市场视图仅为自选迷你图保留的 clean-mark 数量。 */
  public static final int MARKET_VIEW_CLEAN_MARKS = 24;

  /** 多周期图表保留的最大 committed 样本数，足以覆盖约 31 个 60-tick 游戏日。 */
  public static final int MAX_RECENT_PRICE_SAMPLES =
      RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES;

  /** 读取时捕获的运行时身份。 */
  private final SessionRuntimeIdentityV1 identity;

  /** 已提交账户快照。 */
  private final CashAccountSnapshotV1 account;

  /** 不可变已提交持仓 lot。 */
  private final List<PositionLotV1> positions;

  /** 不可变活动订单视图。 */
  private final List<OrderReadViewV1> activeOrders;

  /** 不可变终态订单视图；只用于历史展示，不能进入撤单动作。 */
  private final List<OrderReadViewV1> terminalOrders;

  /** 该账户的不可变已提交成交记录。 */
  private final List<FillStagedCommitRecordV1> fills;

  /** 终端展示所需的最小成交视图；Rust 适配器可只提供此列表。 */
  private final List<TradingFillViewV1> fillViews;

  /** 同一账户快照中的有界已提交账本流水。 */
  private final List<AccountLedgerEventV1> recentLedgerEvents;

  /** 同一账户读视图中的已实现盈亏；旧构造器不提供。 */
  private final OptionalLong realizedPnlMinorUnits;

  /** Rust 已计算账户估值摘要；旧构造器显式不可用。 */
  private final AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary;

  /** Rust 已计算、按标的索引的生命周期终止就绪摘要；旧构造器为空。 */
  private final Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses;

  /** 旧单市场 getter 使用的显式主工具。 */
  private final String primaryInstrumentId;

  /** 按确定性工具顺序排列的不可变已提交市场。 */
  private final Map<String, FillStagedCommitMarketStateV1> markets;

  /** 存在前序 tick 时，按工具记录的上一已提交 clean mark。 */
  private final Map<String, Price> previousCleanMarks;

  /** 终端图使用的有界按工具已提交 clean-mark 历史。 */
  private final Map<String, List<Price>> recentCleanMarks;

  /** 带游戏日和 tick 身份的多周期图表历史。 */
  private final Map<String, List<CommittedPriceSampleV1>> recentPriceSamples;

  /** 同一读窗口下的可选已提交股票风险结果。 */
  private final Optional<StockRiskResultV1> riskResult;

  /** 同一 READ_RISK 窗口中按标的排序的熔断证据；旧构造器为空。 */
  private final List<CircuitBreakerEvidenceV1> circuitBreakerEvidence;

  /** 同一 observation 捕获的全局账本 tick；旧构造器或非 live 来源为空。 */
  private final OptionalLong cashTradingLedgerTick;

  /** 可选的主已提交市场状态。 */
  private final FillStagedCommitMarketStateV1 marketState;

  /**
   * 创建一个一致性读快照。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param marketState 可选已提交市场状态
   * @throws NullPointerException 必填参数或集合元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 市场代际与运行时代际不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      FillStagedCommitMarketStateV1 marketState) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        marketState == null ? null : marketState.snapshot().instrumentId(),
        marketState == null
            ? Collections.<String, FillStagedCommitMarketStateV1>emptyMap()
            : Collections.singletonMap(marketState.snapshot().instrumentId(), marketState),
        Collections.<String, Price>emptyMap());
  }

  /**
   * 使用显式主市场创建一个一致性读快照。
   *
   * <p>全部市场状态按确定性字典序复制。主身份单独保留，使主工具不是字典序首个工具时 {@link #marketState()} 仍保持兼容语义。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param primaryInstrumentId 显式主工具；无市场时为 {@code null}
   * @param marketStates 按工具索引的已提交市场状态
   * @throws NullPointerException 必填参数或 map 元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 主工具缺失或市场代际不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        primaryInstrumentId,
        marketStates,
        Collections.<String, Price>emptyMap());
  }

  /**
   * 使用前序 clean mark 创建一个一致性读快照。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param primaryInstrumentId 显式主工具；无市场时为 {@code null}
   * @param marketStates 按工具索引的已提交市场状态
   * @param previousCleanMarks 按工具记录的上一 clean mark
   * @throws NullPointerException 必填参数或 map 元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 主工具或前序标记不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        null);
  }

  /**
   * 使用可选已提交股票风险创建一个一致性读快照。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param primaryInstrumentId 显式主工具；无市场时为 {@code null}
   * @param marketStates 按工具索引的已提交市场状态
   * @param previousCleanMarks 按工具记录的上一 clean mark
   * @param riskResult 基于同一已提交视图计算的可选股票风险结果
   * @throws NullPointerException 必填参数或 map 元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 主工具或前序标记不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        Collections.<FillStagedCommitRecordV1>emptyList(),
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult);
  }

  /**
   * 使用已提交账户成交创建一个一致性读快照。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param fills 同一账户的已提交成交记录
   * @param primaryInstrumentId 显式主工具；无市场时为 {@code null}
   * @param marketStates 按工具索引的已提交市场状态
   * @param previousCleanMarks 按工具记录的上一 clean mark
   * @param riskResult 基于同一已提交视图计算的可选股票风险结果
   * @throws NullPointerException 必填参数或集合元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 成交、主工具或前序标记不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        Collections.<String, List<Price>>emptyMap());
  }

  /**
   * 使用有界已提交 clean-mark 历史创建一个一致性读快照。
   *
   * @param identity 读取时捕获的运行时身份
   * @param account 已提交账户快照
   * @param positions 已提交持仓 lot
   * @param activeOrders 已提交活动订单视图
   * @param fills 同一账户的已提交成交记录
   * @param primaryInstrumentId 显式主工具；无市场时为 {@code null}
   * @param marketStates 按工具索引的已提交市场状态
   * @param previousCleanMarks 按工具记录的上一 clean mark
   * @param riskResult 可选已提交股票风险结果
   * @param recentCleanMarks 按工具索引的有界 clean-mark 历史
   * @throws NullPointerException 必填参数、map 元素或价格为 {@code null} 时抛出
   * @throws IllegalArgumentException 成交、市场或历史身份不一致时抛出
   */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        Collections.<String, List<CommittedPriceSampleV1>>emptyMap());
  }

  /** 使用带日/tick 的多周期价格样本创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        deriveFillViews(fills, identity, account));
  }

  /** 使用显式终端成交视图创建完整读快照；完整成交证据可为空。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        null,
        false,
        OptionalLong.empty(),
        Collections.<AccountLedgerEventV1>emptyList());
  }

  /** 使用同一 READ_RISK 的完整风险与熔断证据创建读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        OptionalLong.empty());
  }

  /** 使用同一账户读视图的已实现盈亏聚合创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        realizedPnlMinorUnits,
        Collections.<AccountLedgerEventV1>emptyList());
  }

  /** 使用同一账户快照的有界账本流水创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        true,
        realizedPnlMinorUnits,
        recentLedgerEvents);
  }

  /** 使用与活动订单同窗口捕获的终态订单创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        true,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        terminalOrders);
  }

  /** 使用与快照 observation 绑定的全局账本 tick 创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders,
      OptionalLong cashTradingLedgerTick) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        terminalOrders,
        cashTradingLedgerTick,
        AccountUnrealizedPnlReadViewV1.unavailable());
  }

  /** 使用 Rust 已计算账户估值摘要创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders,
      OptionalLong cashTradingLedgerTick,
      AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        terminalOrders,
        cashTradingLedgerTick,
        unrealizedPnlSummary,
        Collections.<String, CompanyLifecycleTerminalStatusReadViewV1>emptyMap());
  }

  /** 使用 Rust 已计算账户估值和生命周期终止就绪摘要创建完整读快照。 */
  public CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders,
      OptionalLong cashTradingLedgerTick,
      AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary,
      Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        true,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        terminalOrders,
        cashTradingLedgerTick,
        unrealizedPnlSummary,
        lifecycleTerminalStatuses);
  }

  private CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      boolean circuitBreakerEvidenceProvided,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        circuitBreakerEvidenceProvided,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        Collections.<OrderReadViewV1>emptyList(),
        OptionalLong.empty(),
        AccountUnrealizedPnlReadViewV1.unavailable(),
        Collections.<String, CompanyLifecycleTerminalStatusReadViewV1>emptyMap());
  }

  private CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      boolean circuitBreakerEvidenceProvided,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders) {
    this(
        identity,
        account,
        positions,
        activeOrders,
        fills,
        primaryInstrumentId,
        marketStates,
        previousCleanMarks,
        riskResult,
        recentCleanMarks,
        recentPriceSamples,
        fillViews,
        circuitBreakerEvidence,
        circuitBreakerEvidenceProvided,
        realizedPnlMinorUnits,
        recentLedgerEvents,
        terminalOrders,
        OptionalLong.empty(),
        AccountUnrealizedPnlReadViewV1.unavailable(),
        Collections.<String, CompanyLifecycleTerminalStatusReadViewV1>emptyMap());
  }

  private CoreSessionRuntimeReadSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> positions,
      List<OrderReadViewV1> activeOrders,
      List<FillStagedCommitRecordV1> fills,
      String primaryInstrumentId,
      Map<String, FillStagedCommitMarketStateV1> marketStates,
      Map<String, Price> previousCleanMarks,
      StockRiskResultV1 riskResult,
      Map<String, List<Price>> recentCleanMarks,
      Map<String, List<CommittedPriceSampleV1>> recentPriceSamples,
      List<TradingFillViewV1> fillViews,
      List<CircuitBreakerEvidenceV1> circuitBreakerEvidence,
      boolean circuitBreakerEvidenceProvided,
      OptionalLong realizedPnlMinorUnits,
      List<AccountLedgerEventV1> recentLedgerEvents,
      List<OrderReadViewV1> terminalOrders,
      OptionalLong cashTradingLedgerTick,
      AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary,
      Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.account = Objects.requireNonNull(account, "account");
    this.positions = copyPositions(positions);
    this.activeOrders = copyOrders(activeOrders, false, "activeOrders", identity, account);
    this.terminalOrders = copyOrders(terminalOrders, true, "terminalOrders", identity, account);
    this.fills = copyFills(fills, identity, account);
    this.fillViews = copyFillViews(fillViews, identity, account);
    this.recentLedgerEvents = copyLedgerEvents(recentLedgerEvents);
    this.realizedPnlMinorUnits =
        Objects.requireNonNull(realizedPnlMinorUnits, "realizedPnlMinorUnits");
    this.cashTradingLedgerTick =
        requireOptionalNonNegative(cashTradingLedgerTick, "cashTradingLedgerTick");
    this.unrealizedPnlSummary =
        Objects.requireNonNull(unrealizedPnlSummary, "unrealizedPnlSummary");
    Objects.requireNonNull(marketStates, "marketStates");
    TreeMap<String, FillStagedCommitMarketStateV1> copiedMarkets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    String marketGeneration = null;
    Long marketDay = null;
    Long marketTick = null;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : marketStates.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
      FillStagedCommitMarketStateV1 state = Objects.requireNonNull(entry.getValue(), "marketState");
      if (!instrumentId.equals(state.snapshot().instrumentId())) {
        throw new IllegalArgumentException("market key differs from market instrument");
      }
      if (!identity.generationId().value().equals(state.snapshot().generationId())) {
        throw new IllegalArgumentException("market state generation must match runtime generation");
      }
      if (marketGeneration == null) {
        marketGeneration = state.snapshot().generationId();
        marketDay = Long.valueOf(state.snapshot().dayId());
        marketTick = Long.valueOf(state.snapshot().tick());
      } else if (!marketGeneration.equals(state.snapshot().generationId())
          || marketDay.longValue() != state.snapshot().dayId()
          || marketTick.longValue() != state.snapshot().tick()) {
        throw new IllegalArgumentException("market lanes must share one generation/day/tick");
      }
      copiedMarkets.put(instrumentId, state);
    }
    this.markets = Collections.unmodifiableMap(copiedMarkets);
    Objects.requireNonNull(lifecycleTerminalStatuses, "lifecycleTerminalStatuses");
    TreeMap<String, CompanyLifecycleTerminalStatusReadViewV1> copiedLifecycle =
        new TreeMap<String, CompanyLifecycleTerminalStatusReadViewV1>();
    for (Map.Entry<String, CompanyLifecycleTerminalStatusReadViewV1> entry :
        lifecycleTerminalStatuses.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "lifecycleInstrumentId");
      CompanyLifecycleTerminalStatusReadViewV1 status =
          Objects.requireNonNull(entry.getValue(), "lifecycleTerminalStatus");
      if (!instrumentId.equals(status.instrumentId()) || !copiedMarkets.containsKey(instrumentId)) {
        throw new IllegalArgumentException(
            "lifecycle terminal status must match a current market instrument");
      }
      copiedLifecycle.put(instrumentId, status);
    }
    this.lifecycleTerminalStatuses = Collections.unmodifiableMap(copiedLifecycle);
    this.circuitBreakerEvidence =
        copyCircuitBreakerEvidence(
            circuitBreakerEvidence, copiedMarkets, circuitBreakerEvidenceProvided);
    Objects.requireNonNull(previousCleanMarks, "previousCleanMarks");
    TreeMap<String, Price> copiedPreviousMarks = new TreeMap<String, Price>();
    for (Map.Entry<String, Price> entry : previousCleanMarks.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "previousInstrumentId");
      if (!copiedMarkets.containsKey(instrumentId)) {
        throw new IllegalArgumentException("previous clean mark has no matching current market");
      }
      copiedPreviousMarks.put(
          instrumentId, Objects.requireNonNull(entry.getValue(), "previousCleanMark"));
    }
    this.previousCleanMarks = Collections.unmodifiableMap(copiedPreviousMarks);
    Objects.requireNonNull(recentCleanMarks, "recentCleanMarks");
    TreeMap<String, List<Price>> copiedRecentMarks = new TreeMap<String, List<Price>>();
    for (Map.Entry<String, List<Price>> entry : recentCleanMarks.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "recentInstrumentId");
      if (!copiedMarkets.containsKey(instrumentId)) {
        throw new IllegalArgumentException("recent clean marks have no matching current market");
      }
      List<Price> values = Objects.requireNonNull(entry.getValue(), "recentCleanMarks value");
      int from = Math.max(0, values.size() - MAX_RECENT_CLEAN_MARKS);
      List<Price> copiedValues = new ArrayList<Price>(values.size() - from);
      for (int index = from; index < values.size(); index++) {
        copiedValues.add(Objects.requireNonNull(values.get(index), "recent clean mark"));
      }
      copiedRecentMarks.put(instrumentId, Collections.unmodifiableList(copiedValues));
    }
    this.recentCleanMarks = Collections.unmodifiableMap(copiedRecentMarks);
    Objects.requireNonNull(recentPriceSamples, "recentPriceSamples");
    TreeMap<String, List<CommittedPriceSampleV1>> copiedSamples =
        new TreeMap<String, List<CommittedPriceSampleV1>>();
    for (Map.Entry<String, List<CommittedPriceSampleV1>> entry : recentPriceSamples.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "sampleInstrumentId");
      if (!copiedMarkets.containsKey(instrumentId)) {
        throw new IllegalArgumentException("price samples have no matching current market");
      }
      List<CommittedPriceSampleV1> values =
          Objects.requireNonNull(entry.getValue(), "recentPriceSamples value");
      int from = Math.max(0, values.size() - MAX_RECENT_PRICE_SAMPLES);
      List<CommittedPriceSampleV1> copiedValues =
          new ArrayList<CommittedPriceSampleV1>(values.size() - from);
      CommittedPriceSampleV1 previous = null;
      for (int index = from; index < values.size(); index++) {
        CommittedPriceSampleV1 sample =
            Objects.requireNonNull(values.get(index), "recent price sample");
        if (previous != null && sample.compareTo(previous) < 0) {
          throw new IllegalArgumentException("price samples must be ordered");
        }
        copiedValues.add(sample);
        previous = sample;
      }
      copiedSamples.put(instrumentId, Collections.unmodifiableList(copiedValues));
    }
    this.recentPriceSamples = Collections.unmodifiableMap(copiedSamples);
    this.riskResult = Optional.ofNullable(riskResult);
    if (primaryInstrumentId != null && !copiedMarkets.containsKey(primaryInstrumentId)) {
      throw new IllegalArgumentException("primary market is not present in marketStates");
    }
    this.primaryInstrumentId = primaryInstrumentId;
    this.marketState = primaryInstrumentId == null ? null : copiedMarkets.get(primaryInstrumentId);
  }

  /**
   * 返回读取时捕获的运行时身份。
   *
   * @return 不可变运行时身份
   */
  public SessionRuntimeIdentityV1 identity() {
    return identity;
  }

  /**
   * 返回已提交账户快照。
   *
   * @return 不可变账户快照
   */
  public CashAccountSnapshotV1 account() {
    return account;
  }

  /**
   * 返回已提交持仓 lot。
   *
   * @return 不可修改持仓列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<PositionLotV1> positions() {
    return positions;
  }

  /**
   * 返回已提交活动订单。
   *
   * @return 不可修改活动订单列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<OrderReadViewV1> activeOrders() {
    return activeOrders;
  }

  /**
   * 返回已提交终态订单。
   *
   * @return 不可修改终态订单列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<OrderReadViewV1> terminalOrders() {
    return terminalOrders;
  }

  /**
   * 返回同一账户和代际的已提交成交记录。
   *
   * @return 不可修改成交列表
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<FillStagedCommitRecordV1> fills() {
    return fills;
  }

  /**
   * 返回终端成交展示视图。
   *
   * @return 不可修改的成交视图
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<TradingFillViewV1> fillViews() {
    return fillViews;
  }

  /**
   * 返回同一账户快照中的有界已提交账本流水。
   *
   * @return 从新到旧排列的不可变流水
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<AccountLedgerEventV1> recentLedgerEvents() {
    return recentLedgerEvents;
  }

  /**
   * 返回同一 Rust 账户读视图提供的已实现盈亏聚合。
   *
   * @return 可选的已实现盈亏金额；旧快照或非 Rust 来源为空
   */
  public OptionalLong realizedPnlMinorUnits() {
    return realizedPnlMinorUnits;
  }

  /**
   * 返回 Rust 已计算的逐工具持仓市值、未实现盈亏和账户摘要。
   *
   * @return 不可变估值摘要；旧快照或非 Rust 来源显式不可用
   */
  public AccountUnrealizedPnlReadViewV1 unrealizedPnlSummary() {
    return unrealizedPnlSummary;
  }

  /** 返回指定标的由 Rust 已计算的生命周期终止就绪摘要。 */
  public Optional<CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatus(
      String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    return Optional.ofNullable(lifecycleTerminalStatuses.get(instrumentId));
  }

  /** 返回全部 Rust 已计算生命周期终止就绪摘要。 */
  public Map<String, CompanyLifecycleTerminalStatusReadViewV1> lifecycleTerminalStatuses() {
    return lifecycleTerminalStatuses;
  }

  /**
   * 返回与快照 observation 同一读取绑定的全局账本 tick。
   *
   * @return 可选的全局账本 tick；旧来源或非 live 快照为空
   */
  public OptionalLong cashTradingLedgerTick() {
    return cashTradingLedgerTick;
  }

  /**
   * 存在时返回已提交市场状态。
   *
   * @return 可选市场状态
   */
  public Optional<FillStagedCommitMarketStateV1> marketState() {
    return Optional.ofNullable(marketState);
  }

  /**
   * 按确定性工具顺序返回全部已提交市场。
   *
   * @return 不可变工具到市场 map
   */
  public Map<String, FillStagedCommitMarketStateV1> marketStates() {
    return markets;
  }

  /**
   * 存在时返回指定工具的上一已提交 clean mark。
   *
   * @param instrumentId 稳定工具身份
   * @return 可选上一 clean mark
   */
  public Optional<Price> previousCleanMark(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    return Optional.ofNullable(previousCleanMarks.get(instrumentId));
  }

  /**
   * 返回指定工具的有界已提交 clean-mark 历史。
   *
   * @param instrumentId 稳定工具身份
   * @return 从旧到新的不可变历史
   */
  public List<Price> recentCleanMarks(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    List<Price> values = recentCleanMarks.get(instrumentId);
    return values == null ? Collections.<Price>emptyList() : values;
  }

  /**
   * 返回带游戏日/tick 身份的多周期价格样本。
   *
   * @param instrumentId 稳定工具身份
   * @return 从旧到新的不可变样本
   */
  public List<CommittedPriceSampleV1> recentPriceSamples(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    List<CommittedPriceSampleV1> values = recentPriceSamples.get(instrumentId);
    return values == null ? Collections.<CommittedPriceSampleV1>emptyList() : values;
  }

  /**
   * 返回基于同一已提交读窗口计算的股票风险结果。
   *
   * @return 可选股票风险结果
   */
  public Optional<StockRiskResultV1> riskResult() {
    return riskResult;
  }

  /**
   * 返回同一 READ_RISK observation 和当前市场集合的熔断证据。
   *
   * @return 按标的排序的不可变证据；旧构造器创建的快照为空
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<CircuitBreakerEvidenceV1> circuitBreakerEvidence() {
    return circuitBreakerEvidence;
  }

  private static List<CircuitBreakerEvidenceV1> copyCircuitBreakerEvidence(
      List<CircuitBreakerEvidenceV1> values,
      Map<String, FillStagedCommitMarketStateV1> markets,
      boolean provided) {
    if (!provided) {
      return Collections.emptyList();
    }
    Objects.requireNonNull(values, "circuitBreakerEvidence");
    List<CircuitBreakerEvidenceV1> copied = new ArrayList<CircuitBreakerEvidenceV1>(values.size());
    String previousInstrumentId = null;
    Long evaluationDay = null;
    Long evaluationTick = null;
    for (CircuitBreakerEvidenceV1 value : values) {
      CircuitBreakerEvidenceV1 evidence = Objects.requireNonNull(value, "circuitBreakerEvidence");
      if (previousInstrumentId != null
          && previousInstrumentId.compareTo(evidence.instrumentId()) >= 0) {
        throw new IllegalArgumentException("circuit breaker evidence must be sorted and unique");
      }
      FillStagedCommitMarketStateV1 market = markets.get(evidence.instrumentId());
      if (market == null
          || market.snapshot().dayId() != evidence.evaluationDay()
          || market.snapshot().tick() != evidence.evaluationTick()) {
        throw new IllegalArgumentException(
            "circuit breaker evidence has no matching current market observation");
      }
      if ((evaluationDay != null
          && (evaluationDay.longValue() != evidence.evaluationDay()
              || evaluationTick.longValue() != evidence.evaluationTick()))) {
        throw new IllegalArgumentException(
            "circuit breaker evidence does not share one evaluation fence");
      }
      evaluationDay = Long.valueOf(evidence.evaluationDay());
      evaluationTick = Long.valueOf(evidence.evaluationTick());
      previousInstrumentId = evidence.instrumentId();
      copied.add(evidence);
    }
    if (copied.size() != markets.size()) {
      throw new IllegalArgumentException(
          "circuit breaker evidence must exactly cover current quote instruments");
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<PositionLotV1> copyPositions(List<PositionLotV1> values) {
    Objects.requireNonNull(values, "positions");
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(values.size());
    for (PositionLotV1 value : values) {
      copied.add(Objects.requireNonNull(value, "position"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<OrderReadViewV1> copyOrders(
      List<OrderReadViewV1> values,
      boolean terminal,
      String label,
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account) {
    Objects.requireNonNull(values, label);
    List<OrderReadViewV1> copied = new ArrayList<OrderReadViewV1>(values.size());
    for (OrderReadViewV1 value : values) {
      OrderReadViewV1 view = Objects.requireNonNull(value, label + " entry");
      if (view.order().status().isTerminal() != terminal) {
        throw new IllegalArgumentException(label + " contains an order in the wrong bucket");
      }
      if (!account.accountId().equals(view.order().accountId())
          || !identity.generationId().equals(view.order().generationId())) {
        throw new IllegalArgumentException(label + " identity differs from the read snapshot");
      }
      copied.add(view);
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<FillStagedCommitRecordV1> copyFills(
      List<FillStagedCommitRecordV1> values,
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account) {
    Objects.requireNonNull(values, "fills");
    List<FillStagedCommitRecordV1> copied = new ArrayList<FillStagedCommitRecordV1>(values.size());
    for (FillStagedCommitRecordV1 value : values) {
      FillStagedCommitRecordV1 record = Objects.requireNonNull(value, "fill");
      if (!account.accountId().equals(record.accountId())
          || !identity.generationId().equals(record.generationId())) {
        throw new IllegalArgumentException("fill identity differs from the read snapshot");
      }
      copied.add(record);
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<TradingFillViewV1> deriveFillViews(
      List<FillStagedCommitRecordV1> values,
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account) {
    Objects.requireNonNull(values, "fills");
    List<TradingFillViewV1> result = new ArrayList<TradingFillViewV1>(values.size());
    for (FillStagedCommitRecordV1 value : values) {
      FillStagedCommitRecordV1 record = Objects.requireNonNull(value, "fill");
      if (!account.accountId().equals(record.accountId())
          || !identity.generationId().equals(record.generationId())) {
        throw new IllegalArgumentException("fill view identity differs from the read snapshot");
      }
      result.add(TradingFillViewV1.fromRecord(record));
    }
    return Collections.unmodifiableList(result);
  }

  private static List<TradingFillViewV1> copyFillViews(
      List<TradingFillViewV1> values,
      SessionRuntimeIdentityV1 identity,
      CashAccountSnapshotV1 account) {
    Objects.requireNonNull(values, "fillViews");
    List<TradingFillViewV1> copied = new ArrayList<TradingFillViewV1>(values.size());
    for (TradingFillViewV1 value : values) {
      TradingFillViewV1 view = Objects.requireNonNull(value, "fillView");
      if (!account.accountId().equals(view.accountId())
          || !identity.generationId().equals(view.generationId())) {
        throw new IllegalArgumentException("fill view identity differs from the read snapshot");
      }
      copied.add(view);
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<AccountLedgerEventV1> copyLedgerEvents(List<AccountLedgerEventV1> values) {
    Objects.requireNonNull(values, "recentLedgerEvents");
    if (values.size() > 40) {
      throw new IllegalArgumentException("recent ledger events exceed the protocol limit");
    }
    List<AccountLedgerEventV1> copied = new ArrayList<AccountLedgerEventV1>(values.size());
    for (AccountLedgerEventV1 value : values) {
      copied.add(Objects.requireNonNull(value, "recentLedgerEvent"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static OptionalLong requireOptionalNonNegative(OptionalLong value, String label) {
    OptionalLong checked = Objects.requireNonNull(value, label);
    if (checked.isPresent() && checked.getAsLong() < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return checked;
  }

  /** 比较全部已捕获字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CoreSessionRuntimeReadSnapshotV1)) {
      return false;
    }
    CoreSessionRuntimeReadSnapshotV1 that = (CoreSessionRuntimeReadSnapshotV1) other;
    return identity.equals(that.identity)
        && account.equals(that.account)
        && positions.equals(that.positions)
        && activeOrders.equals(that.activeOrders)
        && terminalOrders.equals(that.terminalOrders)
        && fills.equals(that.fills)
        && fillViews.equals(that.fillViews)
        && recentLedgerEvents.equals(that.recentLedgerEvents)
        && realizedPnlMinorUnits.equals(that.realizedPnlMinorUnits)
        && cashTradingLedgerTick.equals(that.cashTradingLedgerTick)
        && Objects.equals(primaryInstrumentId, that.primaryInstrumentId)
        && markets.equals(that.markets)
        && previousCleanMarks.equals(that.previousCleanMarks)
        && recentCleanMarks.equals(that.recentCleanMarks)
        && recentPriceSamples.equals(that.recentPriceSamples)
        && riskResult.equals(that.riskResult)
        && circuitBreakerEvidence.equals(that.circuitBreakerEvidence)
        && Objects.equals(marketState, that.marketState);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        identity,
        account,
        positions,
        activeOrders,
        terminalOrders,
        fills,
        fillViews,
        recentLedgerEvents,
        realizedPnlMinorUnits,
        cashTradingLedgerTick,
        primaryInstrumentId,
        markets,
        previousCleanMarks,
        recentCleanMarks,
        recentPriceSamples,
        riskResult,
        circuitBreakerEvidence,
        marketState);
  }
}
