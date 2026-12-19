/*
 * 职责：承载创建 fresh core runtime 的不可变 bootstrap 输入。
 * 边界：校验 generation、工具、日内预算、tick 范围、价格顺序和策略对象；不执行装配。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 创建全新核心会话 runtime 的不可变输入。 */
public final class CoreSessionBootstrapSpecV1 {
  /** runtime 的唯一可见 ASCII 标识。 最大长度 128。 不变量：只用于身份绑定，不得回退为 save token。 */
  private final String runtimeId;

  /** 初始市场绑定的保存代际。 全部 opening transaction 和子 owner 必须同代。 不得由调用方在运行期替换。 */
  private final GenerationId generationId;

  /** 初始可交易工具标识。 最大长度 128。 不变量：与 opening transaction 的市场身份一致。 */
  private final String instrumentId;

  /** 初始游戏日。 范围：大于等于 0。 非负校验失败时拒绝创建规格。 */
  private final long dayId;

  /** 初始日包含的 tick 数。 范围：1 到 4096。 必须与全天基础成交量和每 tick 预算闭合。 */
  private final int ticksPerDay;

  /** 初始参考价。 单位：Price raw。 不变量：严格为正且位于 bid 与 ask 之间。 */
  private final Price referencePrice;

  /** 初始 bid。 单位：Price raw。 不变量：正数且不高于参考价。 */
  private final Price bidPrice;

  /** 初始 ask。 单位：Price raw。 不变量：正数且不低于参考价。 */
  private final Price askPrice;

  /** 开盘全天基础成交量。 单位：Quantity units。 不变量：严格为正且等于每 tick 预算乘 tick 数。 */
  private final long baseVolumeAtOpenUnits;

  /** 单个 tick 的基础成交量预算。 单位：Quantity units。 范围：严格为正；乘法必须不溢出。 */
  private final long tickBudgetUnits;

  /** 玩家每日可消耗成交量预算。 单位：Quantity units。 范围：从 0 到全天基础成交量。 */
  private final long dailyPlayerBudgetUnits;

  /** 每个 board lot 包含的数量单位。 */
  private final long lotSizeUnits;

  /** 已提交的 impact 转移策略。 不变量：非空，并由后续市场状态哈希持续绑定。 不得在初代组装后静默替换。 */
  private final FillImpactTransitionPolicyV1 impactPolicy;

  /** 已提交的订单预占策略。 不变量：非空，并绑定初代订单 owner。 不得用默认策略替代调用方注入实例。 */
  private final OrderReservationPolicyV1 reservationPolicy;

  /** 期初账本交易列表。 元素必须非空，列表需要防御性复制。 不变量：交易身份、代际和金额闭包由 opening bootstrap 校验。 */
  private final List<LedgerTransaction> openingTransactions;

  /** 可选的完整参与者开盘输入；生产市场使用真实信号时必须提供。 */
  private final Optional<ParticipantOpenInput> participantOpenInput;

  /** 可选的 tick 零参与者输入；与 participantOpenInput 成对出现。 */
  private final Optional<ParticipantLiquidityInput> participantLiquidityInput;

  /** 可选的跨 tick/跨日参与者来源上下文。 */
  private final Optional<ParticipantMarketContextV1> participantContext;

  /**
   * 创建一份已验证的 fresh-runtime 规格。
   *
   * @param runtimeId 唯一 visible-ASCII runtime id
   * @param generationId 绑定初始市场的 generation
   * @param instrumentId 初始可交易工具
   * @param dayId 非负初始游戏日
   * @param ticksPerDay 当日正 tick 数，范围为 1 到 4096
   * @param referencePrice 正参考价
   * @param bidPrice 不高于参考价的正 bid
   * @param askPrice 不低于参考价的正 ask
   * @param baseVolumeAtOpenUnits 必须等于每 tick 预算乘 tick 数的正全日总量
   * @param tickBudgetUnits 每 tick 正预算
   * @param dailyPlayerBudgetUnits 不超过全日总量的非负玩家日预算
   * @param impactPolicy 已提交 impact 策略
   * @param reservationPolicy 已提交订单预占策略
   * @param openingTransactions 已提交期初 ledger transaction
   * @throws IllegalArgumentException 身份、价格、预算或时间范围非法时抛出
   */
  public CoreSessionBootstrapSpecV1(
      String runtimeId,
      GenerationId generationId,
      String instrumentId,
      long dayId,
      int ticksPerDay,
      Price referencePrice,
      Price bidPrice,
      Price askPrice,
      long baseVolumeAtOpenUnits,
      long tickBudgetUnits,
      long dailyPlayerBudgetUnits,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<LedgerTransaction> openingTransactions) {
    this(
        runtimeId,
        generationId,
        instrumentId,
        dayId,
        ticksPerDay,
        referencePrice,
        bidPrice,
        askPrice,
        baseVolumeAtOpenUnits,
        tickBudgetUnits,
        dailyPlayerBudgetUnits,
        impactPolicy,
        reservationPolicy,
        openingTransactions,
        1L);
  }

  /** 创建带显式 board lot 的 fresh-runtime 规格。 */
  public CoreSessionBootstrapSpecV1(
      String runtimeId,
      GenerationId generationId,
      String instrumentId,
      long dayId,
      int ticksPerDay,
      Price referencePrice,
      Price bidPrice,
      Price askPrice,
      long baseVolumeAtOpenUnits,
      long tickBudgetUnits,
      long dailyPlayerBudgetUnits,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<LedgerTransaction> openingTransactions,
      long lotSizeUnits) {
    this(
        runtimeId,
        generationId,
        instrumentId,
        dayId,
        ticksPerDay,
        referencePrice,
        bidPrice,
        askPrice,
        baseVolumeAtOpenUnits,
        tickBudgetUnits,
        dailyPlayerBudgetUnits,
        impactPolicy,
        reservationPolicy,
        openingTransactions,
        lotSizeUnits,
        Optional.<ParticipantOpenInput>empty(),
        Optional.<ParticipantLiquidityInput>empty(),
        Optional.<ParticipantMarketContextV1>empty());
  }

  /** 创建绑定真实参与者开盘输入的 fresh-runtime 规格。 */
  public CoreSessionBootstrapSpecV1(
      String runtimeId,
      GenerationId generationId,
      String instrumentId,
      long dayId,
      int ticksPerDay,
      Price referencePrice,
      Price bidPrice,
      Price askPrice,
      long baseVolumeAtOpenUnits,
      long tickBudgetUnits,
      long dailyPlayerBudgetUnits,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<LedgerTransaction> openingTransactions,
      long lotSizeUnits,
      Optional<ParticipantOpenInput> participantOpenInput,
      Optional<ParticipantLiquidityInput> participantLiquidityInput) {
    this(
        runtimeId,
        generationId,
        instrumentId,
        dayId,
        ticksPerDay,
        referencePrice,
        bidPrice,
        askPrice,
        baseVolumeAtOpenUnits,
        tickBudgetUnits,
        dailyPlayerBudgetUnits,
        impactPolicy,
        reservationPolicy,
        openingTransactions,
        lotSizeUnits,
        participantOpenInput,
        participantLiquidityInput,
        Optional.<ParticipantMarketContextV1>empty());
  }

  /** 创建绑定完整参与者来源上下文的 fresh-runtime 规格。 */
  public CoreSessionBootstrapSpecV1(
      String runtimeId,
      GenerationId generationId,
      String instrumentId,
      long dayId,
      int ticksPerDay,
      Price referencePrice,
      Price bidPrice,
      Price askPrice,
      long baseVolumeAtOpenUnits,
      long tickBudgetUnits,
      long dailyPlayerBudgetUnits,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<LedgerTransaction> openingTransactions,
      long lotSizeUnits,
      Optional<ParticipantOpenInput> participantOpenInput,
      Optional<ParticipantLiquidityInput> participantLiquidityInput,
      Optional<ParticipantMarketContextV1> participantContext) {
    this.runtimeId = SessionRuntimeText.requireIdentifier(runtimeId, "runtimeId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.instrumentId = SessionRuntimeText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (dayId < 0L) {
      throw new IllegalArgumentException("dayId must be non-negative");
    }
    if (ticksPerDay < 1 || ticksPerDay > 4096) {
      throw new IllegalArgumentException("ticksPerDay must be between 1 and 4096");
    }
    this.dayId = dayId;
    this.ticksPerDay = ticksPerDay;
    this.referencePrice = positivePrice(referencePrice, "referencePrice");
    this.bidPrice = positivePrice(bidPrice, "bidPrice");
    this.askPrice = positivePrice(askPrice, "askPrice");
    if (bidPrice.raw() > referencePrice.raw() || referencePrice.raw() > askPrice.raw()) {
      throw new IllegalArgumentException("prices must satisfy bid <= reference <= ask");
    }
    if (baseVolumeAtOpenUnits <= 0L || tickBudgetUnits <= 0L) {
      throw new IllegalArgumentException("base and tick volumes must be positive");
    }
    long totalTickBudget;
    try {
      totalTickBudget = Math.multiplyExact(tickBudgetUnits, (long) ticksPerDay);
    } catch (ArithmeticException exception) {
      throw new IllegalArgumentException("tick budget overflows the day volume", exception);
    }
    if (totalTickBudget != baseVolumeAtOpenUnits) {
      throw new IllegalArgumentException(
          "baseVolumeAtOpenUnits must equal tickBudgetUnits * ticksPerDay");
    }
    if (dailyPlayerBudgetUnits < 0L || dailyPlayerBudgetUnits > baseVolumeAtOpenUnits) {
      throw new IllegalArgumentException(
          "dailyPlayerBudgetUnits must be between zero and total day volume");
    }
    this.baseVolumeAtOpenUnits = baseVolumeAtOpenUnits;
    this.tickBudgetUnits = tickBudgetUnits;
    this.dailyPlayerBudgetUnits = dailyPlayerBudgetUnits;
    if (lotSizeUnits <= 0L) {
      throw new IllegalArgumentException("lotSizeUnits must be positive");
    }
    this.lotSizeUnits = lotSizeUnits;
    this.impactPolicy = Objects.requireNonNull(impactPolicy, "impactPolicy");
    this.reservationPolicy = Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    Objects.requireNonNull(openingTransactions, "openingTransactions");
    List<LedgerTransaction> copied = new ArrayList<LedgerTransaction>(openingTransactions.size());
    for (LedgerTransaction transaction : openingTransactions) {
      copied.add(Objects.requireNonNull(transaction, "openingTransaction"));
    }
    this.openingTransactions = Collections.unmodifiableList(copied);
    this.participantOpenInput =
        Objects.requireNonNull(participantOpenInput, "participantOpenInput");
    this.participantLiquidityInput =
        Objects.requireNonNull(participantLiquidityInput, "participantLiquidityInput");
    this.participantContext = Objects.requireNonNull(participantContext, "participantContext");
    if (this.participantOpenInput.isPresent() != this.participantLiquidityInput.isPresent()) {
      throw new IllegalArgumentException(
          "participant open and liquidity inputs must be present together");
    }
    if (this.participantOpenInput.isPresent()) {
      ParticipantOpenInput open = this.participantOpenInput.get();
      ParticipantLiquidityInput liquidity = this.participantLiquidityInput.get();
      if (!instrumentId.equals(open.instrumentId())
          || !instrumentId.equals(liquidity.instrumentId())
          || dayId != open.dayId()
          || dayId != liquidity.dayId()
          || liquidity.tick() != 0L
          || !generationId.value().equals(open.generationId())
          || !generationId.value().equals(liquidity.generationId())
          || !open.inputId().equals(liquidity.openInputId())
          || !open.inputHash().equals(liquidity.openInputHash())) {
        throw new IllegalArgumentException(
            "participant inputs do not match bootstrap identity or tick zero");
      }
    }
    if (this.participantContext.isPresent()) {
      ParticipantMarketContextV1 context = this.participantContext.get();
      if (!instrumentId.equals(context.openInput().instrumentId())
          || dayId != context.openInput().dayId()
          || !generationId.value().equals(context.openInput().generationId())) {
        throw new IllegalArgumentException("participant context does not match bootstrap identity");
      }
      if (this.participantOpenInput.isPresent()
          && !this.participantOpenInput.get().inputHash().equals(context.openInput().inputHash())) {
        throw new IllegalArgumentException(
            "participant context open input differs from bootstrap input");
      }
    }
  }

  public String runtimeId() {
    return runtimeId;
  }

  public GenerationId generationId() {
    return generationId;
  }

  public String instrumentId() {
    return instrumentId;
  }

  public long dayId() {
    return dayId;
  }

  public int ticksPerDay() {
    return ticksPerDay;
  }

  public Price referencePrice() {
    return referencePrice;
  }

  public Price bidPrice() {
    return bidPrice;
  }

  public Price askPrice() {
    return askPrice;
  }

  public long baseVolumeAtOpenUnits() {
    return baseVolumeAtOpenUnits;
  }

  public long tickBudgetUnits() {
    return tickBudgetUnits;
  }

  public long dailyPlayerBudgetUnits() {
    return dailyPlayerBudgetUnits;
  }

  public long lotSizeUnits() {
    return lotSizeUnits;
  }

  public FillImpactTransitionPolicyV1 impactPolicy() {
    return impactPolicy;
  }

  public OrderReservationPolicyV1 reservationPolicy() {
    return reservationPolicy;
  }

  public List<LedgerTransaction> openingTransactions() {
    return openingTransactions;
  }

  public Optional<ParticipantOpenInput> participantOpenInput() {
    return participantOpenInput;
  }

  public Optional<ParticipantLiquidityInput> participantLiquidityInput() {
    return participantLiquidityInput;
  }

  public Optional<ParticipantMarketContextV1> participantContext() {
    return participantContext;
  }

  private static Price positivePrice(Price value, String label) {
    Objects.requireNonNull(value, label);
    if (value.raw() <= 0L) {
      throw new IllegalArgumentException(label + " must be positive");
    }
    return value;
  }
}
