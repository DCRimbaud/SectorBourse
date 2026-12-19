/*
 * 职责：为 staged fill commit 测试构造确定性账本、市场和持仓夹具。
 * 边界：夹具只在测试进程内使用，不进入生产 JAR，不共享可变全局状态。
 */

package org.sectorbourse.modules.execution.fill;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedAdapterSnapshot;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitTestSupport;
import org.sectorbourse.application.execution.fill.FillStagedCommitCoordinator;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderRiskPriority;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderSortKeyV1;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedAttributionPort;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedJournalPort;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStagingPort;
import org.sectorbourse.contracts.ledger.LedgerStagingResult;
import org.sectorbourse.contracts.ledger.LedgerStagingToken;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** 用于填充阶段提交测试的共享有效图和窄包装器。 */
public final class FillStagedCommitTestFixture {
  /** 夹具保存生成。 */
  public static final GenerationId GENERATION = new GenerationId("0000000001");

  /** 固定帐户身份。 */
  public static final String ACCOUNT_ID = "account-fill";

  /** 夹具仪器标识。 */
  public static final String INSTRUMENT_ID = "instrument-fill";

  /** 夹具填充标识。 */
  public static final String FILL_ID = "fill-1";

  /** 固定账本交易身份。 */
  public static final String LEDGER_TRANSACTION_ID = "fill-ledger-1";

  /** 灯具归属记录身份。 */
  public static final String IMPACT_RECORD_ID = "impact-fill-1";

  /** 固定参与者输入哈希。 */
  public static final String PARTICIPANT_HASH = hash('a');

  /** 夹具市场基础哈希。 */
  public static final String BASE_HASH = hash('b');

  /** 固定流动性政策哈希。 */
  public static final String POLICY_HASH = hash('c');

  /** 夹具刻度分配策略哈希。 */
  public static final String TICK_POLICY_HASH = hash('d');

  /** 夹具刻度分配曲线哈希。 */
  public static final String CURVE_HASH = hash('e');

  /** 固定参与者开放输入哈希。 */
  public static final String OPEN_INPUT_HASH = hash('f');

  /** 固定参与者开放输入身份。 */
  public static final String OPEN_INPUT_ID = "open-input-1";

  /** 夹具清洁标记。 */
  public static final Price CLEAN_MARK = Price.ofRaw(10_000L);

  /** 夹具填充价格。 */
  public static final Price FILL_PRICE = Price.ofRaw(10_000L);

  /** 创建无状态夹具助手。 */
  private FillStagedCommitTestFixture() {}

  /**
   * 使用种子帐户和空的暂存适配器创建有效场景。
   *
   * @return 隔离有效场景
   */
  public static Scenario validScenario() {
    MutationBarrierV1 mutationBarrier = new ReentrantMutationBarrierV1();
    ImpactState beforeImpact = impact(1L, 0L, 0L, 0L, false);
    FillImpactTransitionPolicyV1 impactPolicy = impactPolicy();
    ImpactState afterImpact =
        TestMarketPriceTransitionPortV1.INSTANCE.transitionImpact(
            impactPolicy,
            beforeImpact,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(100L),
            PARTICIPANT_HASH,
            FILL_ID,
            0L,
            1L,
            RateBps.ofMinorUnits(5L),
            2L);
    LiquidityDayState beforeDay = dayState(0L, Arrays.asList(0L, 0L), 0L, 0L);
    LiquiditySnapshot beforeSnapshot = snapshot(beforeImpact, 0L, 1L);
    FillStagedCommitMarketStateV1 beforeMarket =
        new FillStagedCommitMarketStateV1(beforeSnapshot, beforeDay, beforeImpact);
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(0L), Quantity.ofUnits(0L), 0L);
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(10L), Quantity.ofUnits(10L), 1L);
    ExecutionIntentV1 intent = intent(0L);
    FillProposalV1 proposal =
        new FillProposalV1(
            "proposal-fill-1",
            intent.intentId(),
            GENERATION,
            0L,
            Quantity.ofUnits(10L),
            CLEAN_MARK,
            FILL_PRICE,
            RateBps.ofMinorUnits(1L),
            RateBps.ofMinorUnits(2L),
            RateBps.ofMinorUnits(5L),
            null,
            PARTICIPANT_HASH,
            BASE_HASH);
    LedgerTransaction ledgerTransaction = ledgerTransaction();
    String journalKey =
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            GENERATION, FILL_ID, LEDGER_TRANSACTION_ID, IMPACT_RECORD_ID);
    FillStagedCommitContextV1 context =
        new FillStagedCommitContextV1(
            FILL_ID,
            ACCOUNT_ID,
            GENERATION,
            PARTICIPANT_HASH,
            BASE_HASH,
            beforeBudget,
            afterBudget,
            beforeMarket,
            afterImpact,
            impactPolicy,
            Quantity.ofUnits(10L),
            FILL_PRICE,
            Money.zero(),
            intent,
            proposal,
            null,
            ledgerTransaction,
            LedgerPartitionVersion.of(1L),
            IMPACT_RECORD_ID,
            journalKey);
    return new Scenario(beforeMarket, context, mutationBarrier);
  }

  /**
   * 使用隔离的可变测试字段创建有效的填充上下文。
   *
   * @return 上下文构建器从有效场景初始化
   */
  public static ContextBuilder contextBuilder() {
    return new ContextBuilder(validScenario().context);
  }

  /**
   * 创建一个有效的 TRADE_SETTLEMENT 交易。
   *
   * @return 有效填充账本交易
   */
  public static LedgerTransaction ledgerTransaction() {
    return ledgerTransaction(
        FILL_ID,
        LEDGER_TRANSACTION_ID,
        ACCOUNT_ID,
        OrderSide.BUY,
        Quantity.ofUnits(10L),
        FILL_PRICE,
        Money.zero());
  }

  /**
   * 创建一笔精确的特定方贸易结算交易。
   *
   * @param fillId 填写身份
   * @param transactionId 账本交易身份
   * @param accountId 拥有账户身份
   * @param side 买入或卖出
   * @param quantity 已实现数量
   * @param price 实现价格
   * @param fee 非负费用
   * @return 精确平衡账本交易
   */
  public static LedgerTransaction ledgerTransaction(
      String fillId,
      String transactionId,
      String accountId,
      OrderSide side,
      Quantity quantity,
      Price price,
      Money fee) {
    Money notional = CashMath.priceTimesQuantity(price, quantity);
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>();
    if (side == OrderSide.BUY) {
      postings.add(LedgerPosting.debit(AccountCode.LONG_POSITION, notional));
      if (fee.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      postings.add(LedgerPosting.credit(AccountCode.CASH_FREE, notional.plus(fee)));
    } else {
      Money cashDebit = notional.minus(fee);
      if (cashDebit.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.CASH_FREE, cashDebit));
      } else if (cashDebit.isNegative()) {
        postings.add(LedgerPosting.credit(AccountCode.CASH_FREE, cashDebit.negated()));
      }
      if (fee.isPositive()) {
        postings.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      postings.add(LedgerPosting.credit(AccountCode.LONG_POSITION, notional));
    }
    return new LedgerTransaction(
        transactionId,
        accountId,
        "idem/" + fillId,
        0L,
        LedgerTransactionKind.TRADE_SETTLEMENT,
        LedgerStatus.COMMITTED,
        fillId,
        "sector_bourse.fill/" + fillId,
        postings);
  }

  /**
   * 为种子账户创建一笔有效的开仓交易。
   *
   * @return 有效开仓交易
   */
  public static LedgerTransaction openingTransaction() {
    return new LedgerTransaction(
        "opening-1",
        ACCOUNT_ID,
        "idem/opening-1",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(100_000L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(100_000L))));
  }

  /**
   * 为过时账本测试创建一笔独立交易。
   *
   * @return 有效的干预交易
   */
  public static LedgerTransaction interveningTransaction() {
    return new LedgerTransaction(
        "opening-2",
        ACCOUNT_ID,
        "idem/opening-2",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1_000L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1_000L))));
  }

  /**
   * 创建一种有效的冲击状态。
   *
   * @param stateVersion 冲击状态版本
   * @param permanentImpact 永久影响值
   * @param inventoryPressure 库存压力值
   * @param lastFillSeq 最后提交的填充序列
   * @param pressureReference 是否存在压力参考
   * @return 有效冲击状态
   */
  public static ImpactState impact(
      long stateVersion,
      long permanentImpact,
      long inventoryPressure,
      long lastFillSeq,
      boolean pressureReference) {
    return ImpactState.create(
        1,
        1,
        INSTRUMENT_ID,
        RateBps.ofMinorUnits(permanentImpact),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(inventoryPressure),
        RateBps.ofMinorUnits(100L),
        pressureReference
            ? java.util.Optional.of(PARTICIPANT_HASH)
            : java.util.Optional.<String>empty(),
        pressureReference ? java.util.Optional.of(FILL_ID) : java.util.Optional.<String>empty(),
        0L,
        lastFillSeq,
        "market-math-v1",
        stateVersion);
  }

  /**
   * 从现有状态创建自洽的冲击状态变体。
   *
   * @param source 源状态
   * @param permanentImpact 更换永久影响
   * @param inventoryPressure 替换库存压力
   * @param lastDecayTick 替换最后一个衰减刻度
   * @param mathAlgorithmVersion 替换算法版本
   * @return 自洽冲击状态变体
   */
  public static ImpactState impactVariant(
      ImpactState source,
      RateBps permanentImpact,
      RateBps inventoryPressure,
      long lastDecayTick,
      String mathAlgorithmVersion) {
    return ImpactState.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        source.instrumentId(),
        permanentImpact,
        source.permanentImpactCapBps(),
        inventoryPressure,
        source.inventoryPressureCapBps(),
        source.lastPressureInputHash(),
        source.lastPressureFillId(),
        lastDecayTick,
        source.lastFillSeq(),
        mathAlgorithmVersion,
        source.stateVersion());
  }

  /**
   * 使用显式消耗的数组创建一个有效的一天状态。
   *
   * @param dailyConsumed 每日总消耗量
   * @param consumed 每个刻度消耗的数量
   * @param tickCursor 下一个未处理的刻度
   * @param lastFillSeq 最后提交的填充序列
   * @return 有效日状态
   */
  public static LiquidityDayState dayState(
      long dailyConsumed, List<Long> consumed, long tickCursor, long lastFillSeq) {
    List<Quantity> tickCumulative = Arrays.asList(Quantity.ofUnits(10L), Quantity.ofUnits(20L));
    List<Quantity> tickBudget = Arrays.asList(Quantity.ofUnits(10L), Quantity.ofUnits(10L));
    List<Quantity> tickConsumed = new ArrayList<Quantity>(consumed.size());
    for (Long value : consumed) {
      tickConsumed.add(Quantity.ofUnits(value));
    }
    return LiquidityDayState.create(
        1,
        1,
        INSTRUMENT_ID,
        1L,
        GENERATION.value(),
        1L,
        POLICY_HASH,
        OPEN_INPUT_ID,
        OPEN_INPUT_HASH,
        Quantity.ofUnits(100L),
        2,
        1L,
        TICK_POLICY_HASH,
        tickCumulative,
        tickBudget,
        CURVE_HASH,
        RatePpm.ofUnitInterval(1_000_000L),
        Quantity.ofUnits(20L),
        Quantity.ofUnits(dailyConsumed),
        tickConsumed,
        tickCursor,
        lastFillSeq,
        1L);
  }

  /**
   * 创建根据提供的影响状态投影的一个有效快照。
   *
   * @param impact 源影响状态
   * @param dailyConsumed 每日总消耗量
   * @param stateVersion 快照状态版本
   * @return 有效快照
   */
  public static LiquiditySnapshot snapshot(
      ImpactState impact, long dailyConsumed, long stateVersion) {
    return snapshotWithLot(impact, dailyConsumed, stateVersion, 1L);
  }

  /**
   * 在有效填充后创建预期的市场组合。
   *
   * @return 预期的后态复合
   */
  public static FillStagedCommitMarketStateV1 afterMarketState() {
    ImpactState afterImpact =
        TestMarketPriceTransitionPortV1.INSTANCE.transitionImpact(
            impactPolicy(),
            impact(1L, 0L, 0L, 0L, false),
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(100L),
            PARTICIPANT_HASH,
            FILL_ID,
            0L,
            1L,
            RateBps.ofMinorUnits(5L),
            2L);
    LiquidityDayState afterDay = dayState(10L, Arrays.asList(10L, 0L), 1L, 1L);
    return new FillStagedCommitMarketStateV1(snapshot(afterImpact, 10L, 2L), afterDay, afterImpact);
  }

  /**
   * 创建夹具使用的有效版本化影响转换策略。
   *
   * @return 不可变策略
   */
  public static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  /**
   * 创建一个具有明确批量大小的有效快照。
   *
   * @param impact 源影响状态
   * @param dailyConsumed 每日总消耗量
   * @param stateVersion 快照状态版本
   * @param lotSize 正手数
   * @return 有效快照
   */
  public static LiquiditySnapshot snapshotWithLot(
      ImpactState impact, long dailyConsumed, long stateVersion, long lotSize) {
    return snapshotWithLotAndBaseVolume(impact, dailyConsumed, stateVersion, lotSize, 100L);
  }

  /**
   * 创建一个具有明确批量大小和基本卷的有效快照。
   *
   * @param impact 源影响状态
   * @param dailyConsumed 每日总消耗量
   * @param stateVersion 快照状态版本
   * @param lotSize 正手数
   * @param baseVolumeAtOpen 开盘时的基本体积
   * @return 有效快照
   */
  public static LiquiditySnapshot snapshotWithLotAndBaseVolume(
      ImpactState impact,
      long dailyConsumed,
      long stateVersion,
      long lotSize,
      long baseVolumeAtOpen) {
    return LiquiditySnapshot.create(
        1,
        1,
        INSTRUMENT_ID,
        0L,
        1L,
        GENERATION.value(),
        CLEAN_MARK,
        Price.ofRaw(9_900L),
        Price.ofRaw(10_100L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Quantity.ofUnits(lotSize),
        Quantity.ofUnits(baseVolumeAtOpen),
        Quantity.ofUnits(10L),
        Quantity.ofUnits(20L),
        Quantity.ofUnits(dailyConsumed),
        impact.permanentImpact(),
        RateBps.ofMinorUnits(20L),
        impact.permanentImpactCapBps(),
        impact.inventoryPressureBps(),
        impact.inventoryPressureCapBps(),
        impact.stateVersion(),
        impact.impactStateHash(),
        1L,
        POLICY_HASH,
        BASE_HASH,
        OPEN_INPUT_ID,
        OPEN_INPUT_HASH,
        "liquidity-input-1",
        PARTICIPANT_HASH,
        stateVersion);
  }

  /**
   * 创建一个有效的执行意图。
   *
   * @param createdMoment 意图创造时刻
   * @return 有效的执行意图
   */
  public static ExecutionIntentV1 intent(long createdMoment) {
    return intent(OrderSide.BUY, Quantity.ofUnits(10L), createdMoment);
  }

  /**
   * 为明确的边和数量创建一个有效的执行意图。
   *
   * @param side 买入或卖出
   * @param quantity 积极意向数量
   * @param createdMoment 创建刻度
   * @return 有效的执行意图
   */
  public static ExecutionIntentV1 intent(OrderSide side, Quantity quantity, long createdMoment) {
    return new ExecutionIntentV1(
        "intent-fill-1",
        "client-fill-1",
        GENERATION,
        INSTRUMENT_ID,
        side,
        quantity,
        OrderType.MARKET,
        OrderFillPolicy.REMAINING_ACTIVE,
        null,
        null,
        null,
        new OrderSortKeyV1(
            OrderRiskPriority.NORMAL, CLEAN_MARK, createdMoment, 1L, "order-fill-1"));
  }

  /**
   * 创建具有显式经济和身份字段的完全有效的上下文变体。
   *
   * @param fillId 填写身份
   * @param transactionId 账本交易身份
   * @param impactRecordId 归属身份
   * @param side 买入或卖出
   * @param quantity 正实现数量
   * @param price 实现价格
   * @param fee 非负费用
   * @param realizedPermanentImpact 实现了永久性影响程度
   * @return 完全派生的有效填充上下文
   */
  public static FillStagedCommitContextV1 validContext(
      String fillId,
      String transactionId,
      String impactRecordId,
      OrderSide side,
      Quantity quantity,
      Price price,
      Money fee,
      RateBps realizedPermanentImpact) {
    ImpactState beforeImpact = impact(1L, 0L, 0L, 0L, false);
    LiquidityDayState beforeDay = dayState(0L, Arrays.asList(0L, 0L), 0L, 0L);
    LiquiditySnapshot beforeSnapshot = snapshot(beforeImpact, 0L, 1L);
    FillStagedCommitMarketStateV1 beforeMarket =
        new FillStagedCommitMarketStateV1(beforeSnapshot, beforeDay, beforeImpact);
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(0L), Quantity.ofUnits(0L), 0L);
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, quantity, quantity, 1L);
    FillImpactTransitionPolicyV1 policy = impactPolicy();
    ImpactState afterImpact =
        TestMarketPriceTransitionPortV1.INSTANCE.transitionImpact(
            policy,
            beforeImpact,
            side,
            quantity,
            beforeSnapshot.baseVolumeAtOpen(),
            PARTICIPANT_HASH,
            fillId,
            0L,
            1L,
            realizedPermanentImpact,
            2L);
    ExecutionIntentV1 intent = intent(side, quantity, 0L);
    FillProposalV1 proposal =
        new FillProposalV1(
            "proposal-" + fillId,
            intent.intentId(),
            GENERATION,
            0L,
            quantity,
            CLEAN_MARK,
            price,
            RateBps.ofMinorUnits(1L),
            realizedPermanentImpact,
            realizedPermanentImpact,
            null,
            PARTICIPANT_HASH,
            BASE_HASH);
    LedgerTransaction ledgerTransaction =
        ledgerTransaction(fillId, transactionId, ACCOUNT_ID, side, quantity, price, fee);
    String journalKey =
        FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
            GENERATION, fillId, transactionId, impactRecordId);
    return new FillStagedCommitContextV1(
        fillId,
        ACCOUNT_ID,
        GENERATION,
        PARTICIPANT_HASH,
        BASE_HASH,
        beforeBudget,
        afterBudget,
        beforeMarket,
        afterImpact,
        policy,
        quantity,
        price,
        fee,
        intent,
        proposal,
        null,
        ledgerTransaction,
        LedgerPartitionVersion.of(1L),
        impactRecordId,
        journalKey);
  }

  /** 接收有效的上下文并公开隔离的适配器和账本暂存。 */
  public static final class Scenario {
    /** 初始市场状态。 */
    public final FillStagedCommitMarketStateV1 beforeMarket;

    /** 有效的不可变上下文。 */
    public final FillStagedCommitContextV1 context;

    /** 种子账本所有者。 */
    public final InMemoryLedgerService ledger;

    /** 记录分阶段账本。 */
    public final RecordingLedgerPort ledgerPort;

    /** 市场适配器。 */
    public final FillStagedMarketStatePort market;

    /** 归因适配器。 */
    public final FillStagedAttributionPort attribution;

    /** 期刊适配器。 */
    public final FillStagedJournalPort journal;

    /** 共享聚合屏障。 */
    public final MutationBarrierV1 mutationBarrier;

    /** 初始完整账本快照。 */
    public final org.sectorbourse.modules.accounting.LedgerSnapshot initialLedgerSnapshot;

    /** 初始账本哈希值。 */
    public final String initialLedgerHash;

    /** 初始完整归因指数。 */
    public final InMemoryFillStagedAdapterSnapshot.AttributionState initialAttributionState;

    /** 初始完整期刊索引。 */
    public final InMemoryFillStagedAdapterSnapshot.JournalState initialJournalState;

    /** 用于完整索引快照的仅测试适配器访问。 */
    private final InMemoryFillStagedCommitTestSupport support;

    private Scenario(
        FillStagedCommitMarketStateV1 beforeMarket,
        FillStagedCommitContextV1 context,
        MutationBarrierV1 mutationBarrier) {
      this.beforeMarket = beforeMarket;
      this.context = context;
      this.mutationBarrier = mutationBarrier;
      this.ledger =
          new InMemoryLedgerService(mutationBarrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
      this.ledger.commit(openingTransaction());
      this.support =
          new InMemoryFillStagedCommitTestSupport(
              ledger, GENERATION, beforeMarket, mutationBarrier);
      this.ledgerPort = new RecordingLedgerPort(support.ledgerPort);
      this.market = support.market;
      this.attribution = support.attribution;
      this.journal = support.journal;
      this.initialLedgerSnapshot = ledger.snapshot(ACCOUNT_ID);
      this.initialLedgerHash = ledger.ledgerHash(ACCOUNT_ID);
      this.initialAttributionState = support.attributionState();
      this.initialJournalState = support.journalState();
    }

    /** 针对此场景创建一个协调器。 使用此场景适配器的 @return 协调器 */
    public FillStagedCommitCoordinator coordinator() {
      return new FillStagedCommitCoordinator(
          ledgerPort, market, attribution, journal, mutationBarrier);
    }

    /**
     * 捕获当前的归因索引。
     *
     * @return 完整的不可变归因快照
     */
    public InMemoryFillStagedAdapterSnapshot.AttributionState attributionState() {
      return support.attributionState();
    }

    /**
     * 捕获当前期刊索引。
     *
     * @return 完整的不可变日志快照
     */
    public InMemoryFillStagedAdapterSnapshot.JournalState journalState() {
      return support.journalState();
    }
  }

  /** 仅测试逐个字段上下文构建器。 */
  public static final class ContextBuilder {
    /** 填写身份。 */
    public String fillId = FILL_ID;

    /** 一代。 */
    public GenerationId generationId = GENERATION;

    /** 分类帐帐户。 */
    public String accountId = ACCOUNT_ID;

    /** 参与者输入哈希。 */
    public String participantHash = PARTICIPANT_HASH;

    /** 市场基础哈希。 */
    public String baseHash = BASE_HASH;

    /** 预算前。 */
    public FillStagedCommitBudgetStateV1 beforeBudget;

    /** 预算后。 */
    public FillStagedCommitBudgetStateV1 afterBudget;

    /** 市场综合前。 */
    public FillStagedCommitMarketStateV1 beforeMarket;

    /** 冲击后。 */
    public ImpactState afterImpact;

    /** 影响政策。 */
    public FillImpactTransitionPolicyV1 impactPolicy;

    /** 实际填充量。 */
    public Quantity actualQuantity;

    /** 实际成交价格。 */
    public Price actualPrice;

    /** 结算费。 */
    public Money fee;

    /** 执行意图。 */
    public ExecutionIntentV1 intent;

    /** 填写提案。 */
    public FillProposalV1 proposal;

    /** 可选的余数指令。 */
    public org.sectorbourse.contracts.execution.RemainderInstructionV1 remainder;

    /** 分类帐候选人。 */
    public LedgerTransaction ledgerTransaction;

    /** 预期的账本版本。 */
    public LedgerPartitionVersion expectedLedgerVersion;

    /** 归因身份。 */
    public String impactRecordId = IMPACT_RECORD_ID;

    /** 日记钥匙。 */
    public String journalKey;

    private ContextBuilder(FillStagedCommitContextV1 source) {
      beforeBudget = source.beforeBudget();
      afterBudget = source.afterBudget();
      beforeMarket = source.beforeMarketState();
      afterImpact = source.afterImpactState();
      impactPolicy = source.impactTransitionPolicy();
      actualQuantity = source.actualFillQuantity();
      actualPrice = source.actualFillPrice();
      fee = source.fee();
      intent = source.intent();
      proposal = source.proposal();
      remainder = source.remainderInstruction().orElse(null);
      ledgerTransaction = source.ledgerTransaction();
      expectedLedgerVersion = source.expectedLedgerVersion();
      journalKey = source.journalIdempotencyKey();
    }

    /**
     * 使用当前字段构建上下文。
     *
     * @return 不可变的填充上下文
     */
    public FillStagedCommitContextV1 build() {
      return new FillStagedCommitContextV1(
          fillId,
          accountId,
          generationId,
          participantHash,
          baseHash,
          beforeBudget,
          afterBudget,
          beforeMarket,
          afterImpact,
          impactPolicy,
          actualQuantity,
          actualPrice,
          fee,
          intent,
          proposal,
          remainder,
          ledgerTransaction,
          expectedLedgerVersion,
          impactRecordId,
          journalKey);
    }
  }

  /** 委托记录prepare创建的token的账本端口。 */
  public static final class RecordingLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final InMemoryLedgerStaging delegate;
    private LedgerStagingToken lastPreparedToken;
    private int prepareCalls;
    private int commitCalls;
    private int discardCalls;

    /**
     * 创建一个录音包装器。
     *
     * @param delegate 委托账本暂存端口
     */
    public RecordingLedgerPort(InMemoryLedgerStaging delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      prepareCalls++;
      LedgerAtomicCommitResultV1 result = delegate.executeAtomically(requests, publication);
      if (result.status()
          != org.sectorbourse.contracts.ledger.LedgerAtomicCommitStatusV1.REJECTED) {
        commitCalls++;
      }
      return result;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      prepareCalls++;
      LedgerStagingResult result =
          delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
      lastPreparedToken = result.token().orElse(null);
      return result;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      commitCalls++;
      return delegate.commit(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      discardCalls++;
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }

    /**
     * 返回最后准备的令牌（如果有）。
     *
     * @return 最后准备的令牌或 {@code null}
     */
    public LedgerStagingToken lastPreparedToken() {
      return lastPreparedToken;
    }

    /**
     * 返回准备调用的数量。
     *
     * @return 准备调用计数
     */
    public int prepareCalls() {
      return prepareCalls;
    }

    /**
     * 返回提交调用的数量。
     *
     * @return 提交调用计数
     */
    public int commitCalls() {
      return commitCalls;
    }

    /**
     * 返回丢弃调用的数量。
     *
     * @return 丢弃调用计数
     */
    public int discardCalls() {
      return discardCalls;
    }
  }

  /**
   * 创建重复的小写 SHA-256 夹具。
   *
   * @param value 重复的小写十六进制字符
   * @return 重复哈希夹具
   */
  public static String hash(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
