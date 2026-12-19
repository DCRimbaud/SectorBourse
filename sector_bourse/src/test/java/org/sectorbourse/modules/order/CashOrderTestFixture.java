/*
 * 职责：为现金订单生命周期测试构造账户、市场命令、tick、取消和可见状态夹具。
 * 边界：夹具输入确定且只在测试进程内使用，不持久化或泄漏共享状态。
 */

package org.sectorbourse.modules.order;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntime;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntimeTestSupport;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.CashMarketQuotePort;
import org.sectorbourse.contracts.order.CashMarketQuoteV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.accounting.InMemoryCashAccountReadModel;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** 共享第 3A 阶段测试组件，具有一个真实的承诺账本和共享屏障。 */
public final class CashOrderTestFixture {
  /** 默认帐户身份。 */
  public static final String ACCOUNT_ID = "acct-cash-1";

  /** 默认仪器标识。 */
  public static final String INSTRUMENT_ID = "equity:aaa";

  /** 默认保存生成。 */
  public static final GenerationId GENERATION_ID = new GenerationId("0000000001");

  /** 替代陈旧一代身份。 */
  public static final GenerationId ALT_GENERATION_ID = new GenerationId("0000000002");

  /** 共享聚合屏障。 */
  public final MutationBarrierV1 barrier;

  /** 忠诚的账本所有者。 */
  public final InMemoryLedgerService ledger;

  /** 承诺位置批次商店。 */
  public final InMemoryPositionLotStore lotStore;

  /** 承诺帐户读取模型。 */
  public final InMemoryCashAccountReadModel accountReadModel;

  /** 分阶段账本端口。 */
  public final InMemoryLedgerStaging staging;

  /** 组合市场、归因、日志、分类账和订单填写运行时间。 */
  public final InMemoryFillStagedCommitRuntime fillRuntime;

  /** Bootstrap权限由生命周期和填充运行时共享。 */
  public final FillStagedCommitStage3AuthorityV1 stage3Authority;

  /** 现金订单生命周期和填充服务。 */
  public final CashOrderLifecycleService orders;

  /** 可变的测试引用源。 */
  @SuppressFBWarnings(
      value = "PA_PUBLIC_MUTABLE_OBJECT_ATTRIBUTE",
      justification =
          "The public mutable quote port is the explicit control surface for order tests.")
  public final MutableQuotePort quotes;

  /** 正在测试的应用程序服务。 */
  public final CashTradingApplicationService application;

  /** 创建一个带有默认可交易报价的资金现金账户。 */
  public CashOrderTestFixture() {
    this(defaultPolicy(), null);
  }

  /**
   * 使用呼叫者选择的可信策略创建一个注资现金账户。
   *
   * @param policy 预订和费用政策
   */
  public CashOrderTestFixture(OrderReservationPolicyV1 policy) {
    this(policy, null);
  }

  /**
   * 使用调用者选择的可信策略创建一个装置并填充故障注入器。
   *
   * @param policy 预订和费用政策
   * @param fillFaultInjector 可选填充级故障注入器
   */
  public CashOrderTestFixture(
      OrderReservationPolicyV1 policy, FillStagedCommitFaultInjectorV1 fillFaultInjector) {
    barrier = new ReentrantMutationBarrierV1();
    ledger = new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    lotStore = new InMemoryPositionLotStore(barrier);
    accountReadModel = new InMemoryCashAccountReadModel(ledger, lotStore);
    staging = new InMemoryLedgerStaging(ledger, GENERATION_ID, barrier);
    quotes = new MutableQuotePort();
    FillImpactTransitionPolicyV1 impactPolicy = impactPolicy();
    FillStagedCommitMarketStateV1 initialState = marketState(0L, quotes);
    quotes.bind(initialState);
    stage3Authority = new FillStagedCommitStage3AuthorityV1();
    fillRuntime =
        new InMemoryFillStagedCommitRuntime(
            staging,
            initialState,
            barrier,
            fillFaultInjector,
            impactPolicy,
            lotStore,
            stage3Authority,
            TestMarketPriceTransitionPortV1.INSTANCE);
    orders =
        new CashOrderLifecycleService(
            barrier,
            staging,
            accountReadModel,
            lotStore,
            fillRuntime,
            stage3Authority,
            GENERATION_ID,
            policy);
    application =
        new CashTradingApplicationService(
            barrier, orders, quotes, new ExecutionProjectionPlanner());
  }

  /**
   * 返回默认的零缓冲、零费用测试策略。
   *
   * @return 默认测试策略
   */
  public static OrderReservationPolicyV1 defaultPolicy() {
    return new OrderReservationPolicyV1(
        "cash-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  /**
   * Seeds 通过真实账本承诺了自由现金。
   *
   * @param credits 全部学分用于资助
   */
  public void seedCash(long credits) {
    Money amount = Money.ofCredits(credits);
    ledger.commit(
        new LedgerTransaction(
            "fund-" + credits,
            ACCOUNT_ID,
            "fund-idem-" + credits,
            0L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "cash-order-test/funding",
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, amount),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount))));
  }

  /**
   * 种子一犯了很多。
   *
   * @param lotId 稳定批次标识
   * @param quantity 正数量
   * @param priceRaw 作为原始价格单位的单位成本
   */
  public void seedLot(String lotId, long quantity, long priceRaw) {
    seedLots(
        Arrays.asList(
            new PositionLotV1(
                lotId,
                INSTRUMENT_ID,
                quantity,
                0L,
                Money.ofMinorUnits(priceRaw),
                "seed-" + lotId)));
  }

  /**
   * 种子一份完整的承诺长批次清单。
   *
   * @param lots 完整批次清单
   */
  public void seedLots(List<PositionLotV1> lots) {
    Money totalCost = Money.zero();
    long totalQuantity = 0L;
    for (PositionLotV1 lot : lots) {
      totalCost =
          totalCost.plus(
              Money.ofMinorUnits(
                  Math.multiplyExact(lot.costPerUnit().minorUnits(), lot.signedQuantity())));
      totalQuantity = Math.addExact(totalQuantity, lot.signedQuantity());
    }
    int nextTransaction = ledger.snapshot(ACCOUNT_ID).transactionCount() + 1;
    ledger.commit(
        new LedgerTransaction(
            "seed-position-" + nextTransaction,
            ACCOUNT_ID,
            "seed-position-idem-" + nextTransaction,
            0L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "cash-order-test/position-opening",
            Arrays.asList(
                new LedgerPosting(
                    AccountCode.LONG_POSITION,
                    totalCost,
                    Money.zero(),
                    INSTRUMENT_ID,
                    totalQuantity,
                    null,
                    0,
                    "seed.position"),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, totalCost))));
    lotStore.commitLots(ACCOUNT_ID, lotStore.committedVersion(ACCOUNT_ID) + 1L, lots);
  }

  /**
   * 创建一个客户端提交命令。
   *
   * @param type MVP 订单类型
   * @param side 现金方向
   * @param quantity 请求的整件数量
   * @param limit 可选限制
   * @param trigger 可选触发器
   * @param protection 可选保护
   * @param timeInForce DAY 或 GTC
   * @param idempotencyKey 稳定客户端密钥
   * @param createdMoment 创建刻度
   * @return 不可变的客户端命令
   */
  public OrderSubmissionCommandV1 command(
      OrderType type,
      OrderSide side,
      long quantity,
      Price limit,
      Price trigger,
      RateBps protection,
      TimeInForce timeInForce,
      String idempotencyKey,
      long createdMoment) {
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        type,
        side,
        Quantity.ofUnits(quantity),
        limit,
        trigger,
        protection,
        timeInForce,
        GENERATION_ID,
        idempotencyKey,
        createdMoment);
  }

  /**
   * 使用调用者选择的一代创建一个客户端提交命令。
   *
   * @param type MVP 订单类型
   * @param side 现金方向
   * @param quantity 请求数量
   * @param limit 可选限制
   * @param trigger 可选触发器
   * @param protection 可选保护
   * @param timeInForce DAY 或 GTC
   * @param generationId 保存生成栅栏
   * @param idempotencyKey 稳定客户端密钥
   * @param createdMoment 创建刻度
   * @return 不可变的客户端命令
   */
  public OrderSubmissionCommandV1 commandWithGeneration(
      OrderType type,
      OrderSide side,
      long quantity,
      Price limit,
      Price trigger,
      RateBps protection,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment) {
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        type,
        side,
        Quantity.ofUnits(quantity),
        limit,
        trigger,
        protection,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment);
  }

  /**
   * 创建一个市价订单命令。
   *
   * @param side 现金方向
   * @param quantity 请求数量
   * @param idempotencyKey 稳定客户端密钥
   * @param createdMoment 创建刻度
   * @return 不可变的市场命令
   */
  public OrderSubmissionCommandV1 marketCommand(
      OrderSide side, long quantity, String idempotencyKey, long createdMoment) {
    return command(
        OrderType.MARKET,
        side,
        quantity,
        null,
        null,
        null,
        TimeInForce.GTC,
        idempotencyKey,
        createdMoment);
  }

  /**
   * 为当前订单版本创建一个刻度命令。
   *
   * @param order 当前订单
   * @param tick 执行刻度
   * @param fence 盘中/最终报价栅栏
   * @param tickBudget 剩余刻度预算
   * @param dayBudget 剩余天预算
   * @param lotSize 执行手数
   * @param fillSuffix 独特的填充后缀
   * @return 不可变的刻度命令
   */
  public CashTradingTickCommandV1 tick(
      OrderV2 order,
      long tick,
      ExecutionDayTickFenceV1 fence,
      long tickBudget,
      long dayBudget,
      long lotSize,
      String fillSuffix) {
    return tickWithGeneration(
        order, tick, fence, tickBudget, dayBudget, lotSize, fillSuffix, GENERATION_ID);
  }

  /**
   * 从当前已提交市场父链推进一个真实 tick 并创建对应成交命令。
   *
   * @param order 当前订单
   * @param fence 盘中/最终报价栅栏
   * @param tickBudget 剩余刻度预算
   * @param dayBudget 剩余天预算
   * @param lotSize 执行手数
   * @param fillSuffix 唯一的成交后缀
   * @return 绑定推进后市场状态的成交命令
   */
  public CashTradingTickCommandV1 advanceAndTick(
      OrderV2 order,
      ExecutionDayTickFenceV1 fence,
      long tickBudget,
      long dayBudget,
      long lotSize,
      String fillSuffix) {
    FillStagedCommitMarketStateV1 state =
        fillRuntime
            .advanceSnapshotToNextTick()
            .orElseThrow(
                () -> new IllegalStateException("test market cannot advance to another tick"));
    quotes.bind(state);
    quotes.setImpactContext(
        state.snapshot().baseVolumeAtOpen().units(),
        state.impactState().inventoryPressureBps().minorUnits());
    return new CashTradingTickCommandV1(
        order.accountId(),
        order.orderId(),
        order.version(),
        GENERATION_ID,
        ledger.snapshot(order.accountId()).transactionCount(),
        1L,
        state.snapshot().tick(),
        fence,
        Quantity.ofUnits(tickBudget),
        Quantity.ofUnits(dayBudget),
        Quantity.ofUnits(lotSize),
        repeat('a'),
        repeat('b'),
        "tx-" + fillSuffix,
        "tx-idem-" + fillSuffix,
        "fill-" + fillSuffix,
        0L);
  }

  /**
   * 使用调用者选择的一代创建一个刻度命令。
   *
   * @param order 当前订单
   * @param tick 执行刻度
   * @param fence 盘中/最终报价栅栏
   * @param tickBudget 剩余刻度预算
   * @param dayBudget 剩余天预算
   * @param lotSize 执行手数
   * @param fillSuffix 独特的填充后缀
   * @param generationId 一代围栏
   * @return 不可变的刻度命令
   */
  public CashTradingTickCommandV1 tickWithGeneration(
      OrderV2 order,
      long tick,
      ExecutionDayTickFenceV1 fence,
      long tickBudget,
      long dayBudget,
      long lotSize,
      String fillSuffix,
      GenerationId generationId) {
    return tickWithGlobalSequence(
        order, tick, fence, tickBudget, dayBudget, lotSize, fillSuffix, generationId, 0L);
  }

  /**
   * 创建具有显式生成和统一命令序列栅栏的单次命令。
   *
   * @param order 当前订单
   * @param tick 执行刻度
   * @param fence 盘中/最终报价栅栏
   * @param tickBudget 剩余刻度预算
   * @param dayBudget 剩余天预算
   * @param lotSize 执行手数
   * @param fillSuffix 独特的填充后缀
   * @param generationId 一代围栏
   * @param globalSequenceNo 期望统一的命令序列
   * @return 不可变的刻度命令
   */
  public CashTradingTickCommandV1 tickWithGlobalSequence(
      OrderV2 order,
      long tick,
      ExecutionDayTickFenceV1 fence,
      long tickBudget,
      long dayBudget,
      long lotSize,
      String fillSuffix,
      GenerationId generationId,
      long globalSequenceNo) {
    FillStagedCommitMarketStateV1 state = marketState(tick, quotes);
    quotes.bind(state);
    InMemoryFillStagedCommitRuntimeTestSupport.replaceMarketState(fillRuntime, state);
    return new CashTradingTickCommandV1(
        order.accountId(),
        order.orderId(),
        order.version(),
        generationId,
        ledger.snapshot(order.accountId()).transactionCount(),
        1L,
        tick,
        fence,
        Quantity.ofUnits(tickBudget),
        Quantity.ofUnits(dayBudget),
        Quantity.ofUnits(lotSize),
        repeat('a'),
        repeat('b'),
        "tx-" + fillSuffix,
        "tx-idem-" + fillSuffix,
        "fill-" + fillSuffix,
        globalSequenceNo);
  }

  /**
   * 用一份精确的报价快照替换承诺的测试市场组合。
   *
   * @param tick 提交执行刻度
   */
  public void prepareMarketTick(long tick) {
    FillStagedCommitMarketStateV1 state = marketState(tick, quotes);
    quotes.bind(state);
    InMemoryFillStagedCommitRuntimeTestSupport.replaceMarketState(fillRuntime, state);
  }

  /** 创建用于一次确定性测试价格变动的承诺市场执行状态。 */
  private static FillStagedCommitMarketStateV1 marketState(long tick, MutableQuotePort source) {
    int ticksPerDay = 1024;
    List<Quantity> cumulative = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> budgets = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> consumed = new ArrayList<Quantity>(ticksPerDay);
    for (int index = 0; index < ticksPerDay; index++) {
      budgets.add(Quantity.ofUnits(1000L));
      cumulative.add(Quantity.ofUnits((long) (index + 1) * 1000L));
      consumed.add(Quantity.ofUnits(0L));
    }
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            INSTRUMENT_ID,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            "market-math-v1",
            tick + 1L);
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            INSTRUMENT_ID,
            1L,
            GENERATION_ID.value(),
            1L,
            repeat('c'),
            "open-input",
            repeat('f'),
            Quantity.ofUnits(2_000_000L),
            ticksPerDay,
            1L,
            repeat('d'),
            cumulative,
            budgets,
            repeat('e'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits((long) ticksPerDay * 1000L),
            Quantity.ofUnits(0L),
            consumed,
            tick,
            0L,
            tick + 1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            INSTRUMENT_ID,
            tick,
            1L,
            GENERATION_ID.value(),
            source.referencePrice,
            source.bidPrice,
            source.askPrice,
            source.spreadBps,
            source.effectiveSpreadBps,
            Quantity.ofUnits(1L),
            Quantity.ofUnits(2_000_000L),
            Quantity.ofUnits(1000L),
            Quantity.ofUnits((long) ticksPerDay * 1000L),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            RateBps.ofMinorUnits(100L),
            impact.permanentImpactCapBps(),
            impact.inventoryPressureBps(),
            impact.inventoryPressureCapBps(),
            impact.stateVersion(),
            impact.impactStateHash(),
            1L,
            repeat('c'),
            repeat('b'),
            "open-input",
            repeat('f'),
            "liquidity-input",
            repeat('a'),
            tick + 1L);
    return new FillStagedCommitMarketStateV1(
        snapshot, day, impact, source.status, source.availability, source.executablePrice);
  }

  /** 创建测试运行时使用的确定性影响策略。 */
  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  /**
   * 为一个订单创建取消命令。
   *
   * @param order 当前订单
   * @param target CANCELLED 或 EXPIRED
   * @param reason 稳定取消原因
   * @param tick 取消勾选
   * @param key 稳定命令键
   * @return 不可变取消命令
   */
  public OrderCancelCommandV1 cancel(
      OrderV2 order, OrderStatus target, OrderReasonCode reason, long tick, String key) {
    return new OrderCancelCommandV1(
        order.accountId(),
        order.orderId(),
        order.version(),
        target,
        reason,
        tick,
        GENERATION_ID,
        key);
  }

  /**
   * 读取一份当前订单或测试失败。
   *
   * @param orderId 稳定订单标识
   * @return 已承诺订单
   * @throws AssertionError 如果订单不存在
   */
  public OrderV2 order(String orderId) {
    Optional<org.sectorbourse.contracts.order.OrderReadViewV1> view =
        orders.read(ACCOUNT_ID, orderId);
    if (!view.isPresent()) {
      throw new AssertionError("missing order " + orderId);
    }
    return view.get().order();
  }

  /**
   * 创建一个重复的小写 SHA-256 固定哈希值。
   *
   * @param character 重复的小写十六进制字符
   * @return 64 字符夹具哈希
   */
  public static String repeat(char character) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(character);
    }
    return value.toString();
  }

  /** 带有呼叫计数器的可变承诺报价源。 */
  public static final class MutableQuotePort implements CashMarketQuotePort {
    /** 引用的阅读次数。 */
    public final AtomicInteger calls = new AtomicInteger();

    /** 当前状态。 */
    public volatile InstrumentStatus status = InstrumentStatus.ACTIVE;

    /** 当前可用性。 */
    public volatile InstrumentAvailability availability = InstrumentAvailability.TRADABLE;

    /** 目前参考价格。 */
    public volatile Price referencePrice = Price.ofRaw(100000L);

    /** 当前可执行价格。 */
    public volatile Price executablePrice = Price.ofRaw(100000L);

    /** 当前买入价。 */
    public volatile Price bidPrice = Price.ofRaw(99990L);

    /** 当前要价。 */
    public volatile Price askPrice = Price.ofRaw(100010L);

    /** 当前的基础价差。 */
    public volatile RateBps spreadBps = RateBps.ofMinorUnits(0L);

    /** 当前有效点差。 */
    public volatile RateBps effectiveSpreadBps = RateBps.ofMinorUnits(0L);

    /** 与此报价绑定的承诺快照版本。 */
    private volatile long snapshotStateVersion;

    /** 提交的快照哈希值绑定到此引用。 */
    private volatile String snapshotHash = repeat('0');

    /** 同一快照的每日流动性数量；零表示旧夹具未提供。 */
    private volatile long baseVolumeAtOpenUnits;

    /** 同一快照的带符号库存压力。 */
    private volatile RateBps inventoryPressureBps = RateBps.ofMinorUnits(0L);

    /**
     * 设置一个引用元组。
     *
     * @param nextStatus 仪器状态
     * @param nextAvailability 执行可用性
     * @param referenceRaw 参考价格原始单位
     * @param executableRaw 可执行价格原始单位
     */
    public void set(
        InstrumentStatus nextStatus,
        InstrumentAvailability nextAvailability,
        long referenceRaw,
        long executableRaw) {
      status = nextStatus;
      availability = nextAvailability;
      referencePrice = Price.ofRaw(referenceRaw);
      executablePrice = Price.ofRaw(executableRaw);
      bidPrice = referencePrice;
      askPrice = referencePrice;
    }

    /** 设置订单冲击计算使用的每日流动性和当前库存压力。 */
    public void setImpactContext(
        long nextBaseVolumeAtOpenUnits, long nextInventoryPressureMinorUnits) {
      if (nextBaseVolumeAtOpenUnits < 0L) {
        throw new IllegalArgumentException("baseVolumeAtOpenUnits must be non-negative");
      }
      baseVolumeAtOpenUnits = nextBaseVolumeAtOpenUnits;
      inventoryPressureBps = RateBps.ofMinorUnits(nextInventoryPressureMinorUnits);
    }

    /**
     * 将报价原像字段绑定到一个承诺的市场组合。
     *
     * @param state 承诺市场综合用作报价源
     */
    public void bind(FillStagedCommitMarketStateV1 state) {
      status = state.instrumentStatus();
      availability = state.availability();
      referencePrice = state.snapshot().cleanMark();
      executablePrice = state.executablePrice();
      bidPrice = state.snapshot().bid();
      askPrice = state.snapshot().ask();
      spreadBps = state.snapshot().spreadBps();
      effectiveSpreadBps = state.snapshot().effectiveSpreadBps();
      snapshotStateVersion = state.snapshot().stateVersion();
      snapshotHash = state.snapshot().snapshotHash();
    }

    /**
     * 仅重新绑定焦点分歧测试的执行字段。
     *
     * @param nextStatus 仪器状态
     * @param nextAvailability 执行可用性
     * @param referenceRaw 参考价格原始单位
     * @param executableRaw 可执行价格原始单位
     * @param baseSpreadMinorUnits 基本价差原始单位
     * @param effectiveSpreadMinorUnits 有效点差原始单位
     * @param stateVersion 提交的快照版本
     * @param finalSnapshotHash 提交的最终快照哈希
     */
    public void setSnapshotPreimage(
        InstrumentStatus nextStatus,
        InstrumentAvailability nextAvailability,
        long referenceRaw,
        long executableRaw,
        long baseSpreadMinorUnits,
        long effectiveSpreadMinorUnits,
        long stateVersion,
        String finalSnapshotHash) {
      status = nextStatus;
      availability = nextAvailability;
      referencePrice = Price.ofRaw(referenceRaw);
      executablePrice = Price.ofRaw(executableRaw);
      spreadBps = RateBps.ofMinorUnits(baseSpreadMinorUnits);
      effectiveSpreadBps = RateBps.ofMinorUnits(effectiveSpreadMinorUnits);
      snapshotStateVersion = stateVersion;
      snapshotHash = finalSnapshotHash;
    }

    /** {@inheritDoc} */
    @Override
    public CashMarketQuoteV1 quote(String instrumentId, long tick) {
      calls.incrementAndGet();
      return new CashMarketQuoteV1(
          instrumentId,
          tick,
          status,
          availability,
          referencePrice,
          executablePrice,
          repeat('b'),
          spreadBps,
          effectiveSpreadBps,
          snapshotStateVersion,
          snapshotHash,
          baseVolumeAtOpenUnits,
          RateBps.ofMinorUnits(400L * RateBps.RAW_PER_BPS),
          inventoryPressureBps);
    }
  }
}
