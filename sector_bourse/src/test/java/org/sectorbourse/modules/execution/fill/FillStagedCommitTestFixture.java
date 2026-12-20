/*
 * 职责：为仍消费成交市场组合契约的测试构造确定性有效状态。
 * 边界：只使用不可变契约值，不访问游戏、存档或生产运行时。
 */
package org.sectorbourse.modules.execution.fill;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderRiskPriority;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderSortKeyV1;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerPosting;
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
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** 成交市场组合契约的确定性测试夹具。 */
public final class FillStagedCommitTestFixture {
  /** 夹具保存生成。 */
  public static final GenerationId GENERATION = new GenerationId("0000000001");

  /** 固定账户身份。 */
  public static final String ACCOUNT_ID = "account-fill";

  /** 夹具仪器标识。 */
  public static final String INSTRUMENT_ID = "instrument-fill";

  /** 夹具成交标识。 */
  public static final String FILL_ID = "fill-1";

  /** 固定账本交易身份。 */
  public static final String LEDGER_TRANSACTION_ID = "fill-ledger-1";

  /** 固定归因记录身份。 */
  public static final String IMPACT_RECORD_ID = "impact-fill-1";

  /** 固定参与者输入哈希。 */
  public static final String PARTICIPANT_HASH = hash('a');

  /** 夹具市场基础哈希。 */
  public static final String BASE_HASH = hash('b');

  /** 固定流动性策略哈希。 */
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

  /** 夹具成交价格。 */
  public static final Price FILL_PRICE = Price.ofRaw(10_000L);

  private FillStagedCommitTestFixture() {}

  /** 创建一份可重复使用的有效市场组合和成交上下文。 */
  public static Scenario validScenario() {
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
            ledgerTransaction(),
            LedgerPartitionVersion.of(1L),
            IMPACT_RECORD_ID,
            journalKey);
    return new Scenario(beforeMarket, context);
  }

  /** 接收有效市场组合和成交上下文的只读场景。 */
  public static final class Scenario {
    /** 初始市场状态。 */
    public final FillStagedCommitMarketStateV1 beforeMarket;

    /** 有效的不可变上下文。 */
    public final FillStagedCommitContextV1 context;

    private Scenario(
        FillStagedCommitMarketStateV1 beforeMarket, FillStagedCommitContextV1 context) {
      this.beforeMarket = beforeMarket;
      this.context = context;
    }
  }

  /** 创建夹具使用的有效版本化影响转换策略。 */
  public static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  /** 创建一种有效的冲击状态。 */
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

  /** 使用显式每刻度消耗创建一个有效日状态。 */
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

  /** 创建由指定冲击状态投影的有效流动性快照。 */
  public static LiquiditySnapshot snapshot(
      ImpactState impact, long dailyConsumed, long stateVersion) {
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
        Quantity.ofUnits(1L),
        Quantity.ofUnits(100L),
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

  /** 创建重复的小写十六进制哈希夹具。 */
  public static String hash(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static ExecutionIntentV1 intent(long createdMoment) {
    return new ExecutionIntentV1(
        "intent-fill-1",
        "client-fill-1",
        GENERATION,
        INSTRUMENT_ID,
        OrderSide.BUY,
        Quantity.ofUnits(10L),
        OrderType.MARKET,
        OrderFillPolicy.REMAINING_ACTIVE,
        null,
        null,
        null,
        new OrderSortKeyV1(
            OrderRiskPriority.NORMAL, CLEAN_MARK, createdMoment, 1L, "order-fill-1"));
  }

  private static LedgerTransaction ledgerTransaction() {
    Money notional = CashMath.priceTimesQuantity(FILL_PRICE, Quantity.ofUnits(10L));
    return new LedgerTransaction(
        LEDGER_TRANSACTION_ID,
        ACCOUNT_ID,
        "idem/" + FILL_ID,
        0L,
        LedgerTransactionKind.TRADE_SETTLEMENT,
        LedgerStatus.COMMITTED,
        FILL_ID,
        "sector_bourse.fill/" + FILL_ID,
        Arrays.asList(
            LedgerPosting.debit(AccountCode.LONG_POSITION, notional),
            LedgerPosting.credit(AccountCode.CASH_FREE, notional)));
  }
}
