/*
 * 职责：保存 Rust 熔断状态机针对单个交易标的输出的只读证据。
 * 输入输出：评估时点、策略参数、已接受报价、波动样本和恢复边界进入不可变 Java 契约。
 * 不变量：证据必须属于同一评估日/tick，模式与暂停、日限价、冷却标志严格闭合。
 * 边界：不包含内部证据哈希，不执行订单、风险价替换、持久化或 UI 格式化。
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.OptionalLong;

/** 单个交易标的的不可变熔断证据。 */
public final class CircuitBreakerEvidenceV1 {
  /** 当前 Rust 熔断策略身份。 */
  public static final String RETAIL_POLICY_ID = "circuit-breaker-retail-v1";

  /** 当前 Rust 熔断状态与策略 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  private final String instrumentId;
  private final long evaluationDay;
  private final long evaluationTick;
  private final int stateSchemaVersion;
  private final String policyId;
  private final int policySchemaVersion;
  private final long abnormalTickMoveBpsRaw;
  private final int volatilityMultiple;
  private final int volatilityLookbackTicks;
  private final long pauseTicks;
  private final long dailyLimitMoveBpsRaw;
  private final long multiDayLimitMoveBpsRaw;
  private final long cooldownDays;
  private final long lastTick;
  private final long lastDay;
  private final long lastAcceptedTick;
  private final long lastAcceptedRiskPriceRaw;
  private final long lastAcceptedBidRaw;
  private final long lastAcceptedAskRaw;
  private final long lastObservedPriceRaw;
  private final long currentDayReferencePriceRaw;
  private final int recentMoveSampleCount;
  private final long recentNormalVolatilityBpsRaw;
  private final long latestRecentMoveBpsRaw;
  private final long pausedUntilTick;
  private final long dailyLimitDay;
  private final long cooldownUntilDay;
  private final boolean currentlyPaused;
  private final boolean currentlyDailyLimited;
  private final boolean currentlyInCooldown;
  private final CircuitBreakerModeV1 currentMode;

  /**
   * 创建并校验一份熔断证据。
   *
   * <p>可选字段使用 {@code -1} 作为缺失哨兵，仅允许出现在构造边界；公有读取方法统一转换为 {@link OptionalLong}，避免调用方继续传播哨兵。
   */
  @SuppressWarnings("checkstyle:ParameterNumber")
  public CircuitBreakerEvidenceV1(
      String instrumentId,
      long evaluationDay,
      long evaluationTick,
      int stateSchemaVersion,
      String policyId,
      int policySchemaVersion,
      long abnormalTickMoveBpsRaw,
      int volatilityMultiple,
      int volatilityLookbackTicks,
      long pauseTicks,
      long dailyLimitMoveBpsRaw,
      long multiDayLimitMoveBpsRaw,
      long cooldownDays,
      long lastTick,
      long lastDay,
      long lastAcceptedTick,
      long lastAcceptedRiskPriceRaw,
      long lastAcceptedBidRaw,
      long lastAcceptedAskRaw,
      long lastObservedPriceRaw,
      long currentDayReferencePriceRaw,
      int recentMoveSampleCount,
      long recentNormalVolatilityBpsRaw,
      long latestRecentMoveBpsRaw,
      long pausedUntilTick,
      long dailyLimitDay,
      long cooldownUntilDay,
      boolean currentlyPaused,
      boolean currentlyDailyLimited,
      boolean currentlyInCooldown,
      CircuitBreakerModeV1 currentMode) {
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    requireNonNegative(evaluationDay, "evaluationDay");
    requireNonNegative(evaluationTick, "evaluationTick");
    if (stateSchemaVersion != SCHEMA_VERSION || policySchemaVersion != SCHEMA_VERSION) {
      throw new IllegalArgumentException("circuit breaker schema version is unsupported");
    }
    if (!RETAIL_POLICY_ID.equals(policyId)) {
      throw new IllegalArgumentException("policyId is not the supported retail policy");
    }
    requirePositive(abnormalTickMoveBpsRaw, "abnormalTickMoveBpsRaw");
    if (volatilityMultiple <= 0
        || volatilityLookbackTicks <= 0
        || pauseTicks <= 0L
        || cooldownDays <= 0L) {
      throw new IllegalArgumentException("circuit breaker policy counters must be positive");
    }
    requirePositive(dailyLimitMoveBpsRaw, "dailyLimitMoveBpsRaw");
    requirePositive(multiDayLimitMoveBpsRaw, "multiDayLimitMoveBpsRaw");
    if (abnormalTickMoveBpsRaw >= dailyLimitMoveBpsRaw
        || dailyLimitMoveBpsRaw >= multiDayLimitMoveBpsRaw) {
      throw new IllegalArgumentException("circuit breaker thresholds must be strictly ordered");
    }
    requireOptionalNonNegative(lastTick, "lastTick");
    requireOptionalNonNegative(lastDay, "lastDay");
    requireOptionalNonNegative(lastAcceptedTick, "lastAcceptedTick");
    requireOptionalPositive(lastAcceptedRiskPriceRaw, "lastAcceptedRiskPriceRaw");
    requireOptionalPositive(lastAcceptedBidRaw, "lastAcceptedBidRaw");
    requireOptionalPositive(lastAcceptedAskRaw, "lastAcceptedAskRaw");
    requireOptionalPositive(lastObservedPriceRaw, "lastObservedPriceRaw");
    requireOptionalPositive(currentDayReferencePriceRaw, "currentDayReferencePriceRaw");
    requireOptionalNonNegative(pausedUntilTick, "pausedUntilTick");
    requireOptionalNonNegative(dailyLimitDay, "dailyLimitDay");
    requireOptionalNonNegative(cooldownUntilDay, "cooldownUntilDay");
    if ((lastTick < 0L) != (lastDay < 0L)
        || (lastTick >= 0L && lastTick > evaluationTick)
        || (lastDay >= 0L && lastDay > evaluationDay)) {
      throw new IllegalArgumentException("last observation is outside the evaluation fence");
    }
    boolean acceptedPresent = lastAcceptedRiskPriceRaw >= 0L;
    if (acceptedPresent != (lastAcceptedTick >= 0L)
        || acceptedPresent != (lastAcceptedBidRaw >= 0L)
        || acceptedPresent != (lastAcceptedAskRaw >= 0L)
        || acceptedPresent != (lastObservedPriceRaw >= 0L)
        || acceptedPresent != (currentDayReferencePriceRaw >= 0L)
        || (acceptedPresent && lastDay < 0L)
        || (acceptedPresent && lastAcceptedTick > lastTick)
        || (acceptedPresent && lastAcceptedBidRaw > lastAcceptedAskRaw)) {
      throw new IllegalArgumentException("accepted quote evidence is not closed");
    }
    if (recentMoveSampleCount < 0
        || recentMoveSampleCount > volatilityLookbackTicks
        || recentNormalVolatilityBpsRaw < 0L
        || latestRecentMoveBpsRaw < -1L
        || (recentMoveSampleCount == 0) != (latestRecentMoveBpsRaw < 0L)) {
      throw new IllegalArgumentException("recent volatility evidence is not closed");
    }
    if (pausedUntilTick >= 0L && lastTick >= 0L && pausedUntilTick < lastTick) {
      throw new IllegalArgumentException("pausedUntilTick precedes the last observation");
    }
    boolean paused = pausedUntilTick >= 0L && evaluationTick < pausedUntilTick;
    boolean dailyLimited = dailyLimitDay == evaluationDay;
    boolean inCooldown = cooldownUntilDay >= 0L && evaluationDay < cooldownUntilDay;
    if (currentlyPaused != paused
        || currentlyDailyLimited != dailyLimited
        || currentlyInCooldown != inCooldown
        || currentMode != expectedMode(inCooldown, paused, dailyLimited)) {
      throw new IllegalArgumentException("circuit breaker mode flags are inconsistent");
    }
    this.evaluationDay = evaluationDay;
    this.evaluationTick = evaluationTick;
    this.stateSchemaVersion = stateSchemaVersion;
    this.policyId = policyId;
    this.policySchemaVersion = policySchemaVersion;
    this.abnormalTickMoveBpsRaw = abnormalTickMoveBpsRaw;
    this.volatilityMultiple = volatilityMultiple;
    this.volatilityLookbackTicks = volatilityLookbackTicks;
    this.pauseTicks = pauseTicks;
    this.dailyLimitMoveBpsRaw = dailyLimitMoveBpsRaw;
    this.multiDayLimitMoveBpsRaw = multiDayLimitMoveBpsRaw;
    this.cooldownDays = cooldownDays;
    this.lastTick = lastTick;
    this.lastDay = lastDay;
    this.lastAcceptedTick = lastAcceptedTick;
    this.lastAcceptedRiskPriceRaw = lastAcceptedRiskPriceRaw;
    this.lastAcceptedBidRaw = lastAcceptedBidRaw;
    this.lastAcceptedAskRaw = lastAcceptedAskRaw;
    this.lastObservedPriceRaw = lastObservedPriceRaw;
    this.currentDayReferencePriceRaw = currentDayReferencePriceRaw;
    this.recentMoveSampleCount = recentMoveSampleCount;
    this.recentNormalVolatilityBpsRaw = recentNormalVolatilityBpsRaw;
    this.latestRecentMoveBpsRaw = latestRecentMoveBpsRaw;
    this.pausedUntilTick = pausedUntilTick;
    this.dailyLimitDay = dailyLimitDay;
    this.cooldownUntilDay = cooldownUntilDay;
    this.currentlyPaused = currentlyPaused;
    this.currentlyDailyLimited = currentlyDailyLimited;
    this.currentlyInCooldown = currentlyInCooldown;
    this.currentMode = Objects.requireNonNull(currentMode, "currentMode");
  }

  /** 返回交易标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回生成该证据的游戏日。 */
  public long evaluationDay() {
    return evaluationDay;
  }

  /** 返回生成该证据的游戏 tick。 */
  public long evaluationTick() {
    return evaluationTick;
  }

  /** 返回策略身份。 */
  public String policyId() {
    return policyId;
  }

  /** 返回熔断状态 schema 版本。 */
  public int stateSchemaVersion() {
    return stateSchemaVersion;
  }

  /** 返回熔断策略 schema 版本。 */
  public int policySchemaVersion() {
    return policySchemaVersion;
  }

  /** 返回单 tick 异常门槛，单位为一亿分之一。 */
  public long abnormalTickMoveBpsRaw() {
    return abnormalTickMoveBpsRaw;
  }

  /** 返回正常波动倍数门槛。 */
  public int volatilityMultiple() {
    return volatilityMultiple;
  }

  /** 返回正常波动估计窗口。 */
  public int volatilityLookbackTicks() {
    return volatilityLookbackTicks;
  }

  /** 返回异常 tick 暂停时长。 */
  public long pauseTicks() {
    return pauseTicks;
  }

  /** 返回单日累计门槛，单位为一亿分之一。 */
  public long dailyLimitMoveBpsRaw() {
    return dailyLimitMoveBpsRaw;
  }

  /** 返回三日累计门槛，单位为一亿分之一。 */
  public long multiDayLimitMoveBpsRaw() {
    return multiDayLimitMoveBpsRaw;
  }

  /** 返回三日冷却天数。 */
  public long cooldownDays() {
    return cooldownDays;
  }

  /** 返回最近一次观察 tick。 */
  public OptionalLong lastTick() {
    return optional(lastTick);
  }

  /** 返回最近一次观察游戏日。 */
  public OptionalLong lastDay() {
    return optional(lastDay);
  }

  /** 返回最近一次风险价被接受的 tick。 */
  public OptionalLong lastAcceptedTick() {
    return optional(lastAcceptedTick);
  }

  /** 返回最近接受的风险价原始值。 */
  public OptionalLong lastAcceptedRiskPriceRaw() {
    return optional(lastAcceptedRiskPriceRaw);
  }

  /** 返回最近接受的风险退出买价原始值。 */
  public OptionalLong lastAcceptedBidRaw() {
    return optional(lastAcceptedBidRaw);
  }

  /** 返回最近接受的风险退出卖价原始值。 */
  public OptionalLong lastAcceptedAskRaw() {
    return optional(lastAcceptedAskRaw);
  }

  /** 返回最近观察到的展示价格原始值。 */
  public OptionalLong lastObservedPriceRaw() {
    return optional(lastObservedPriceRaw);
  }

  /** 返回当前游戏日参考价原始值。 */
  public OptionalLong currentDayReferencePriceRaw() {
    return optional(currentDayReferencePriceRaw);
  }

  /** 返回保留的正常波动样本数。 */
  public int recentMoveSampleCount() {
    return recentMoveSampleCount;
  }

  /** 返回正常波动估计，单位为一亿分之一。 */
  public long recentNormalVolatilityBpsRaw() {
    return recentNormalVolatilityBpsRaw;
  }

  /** 返回最近一个正常波动样本。 */
  public OptionalLong latestRecentMoveBpsRaw() {
    return optional(latestRecentMoveBpsRaw);
  }

  /** 返回短时暂停恢复 tick。 */
  public OptionalLong pausedUntilTick() {
    return optional(pausedUntilTick);
  }

  /** 返回当前日限价所属游戏日。 */
  public OptionalLong dailyLimitDay() {
    return optional(dailyLimitDay);
  }

  /** 返回三日冷却恢复游戏日。 */
  public OptionalLong cooldownUntilDay() {
    return optional(cooldownUntilDay);
  }

  /** 返回当前是否处于短时暂停。 */
  public boolean currentlyPaused() {
    return currentlyPaused;
  }

  /** 返回当前是否处于日限价。 */
  public boolean currentlyDailyLimited() {
    return currentlyDailyLimited;
  }

  /** 返回当前是否处于三日冷却。 */
  public boolean currentlyInCooldown() {
    return currentlyInCooldown;
  }

  /** 返回当前最高优先级熔断模式。 */
  public CircuitBreakerModeV1 currentMode() {
    return currentMode;
  }

  private static CircuitBreakerModeV1 expectedMode(
      boolean inCooldown, boolean paused, boolean dailyLimited) {
    if (inCooldown) {
      return CircuitBreakerModeV1.MULTI_DAY_COOLDOWN;
    }
    if (paused) {
      return CircuitBreakerModeV1.PAUSED;
    }
    if (dailyLimited) {
      return CircuitBreakerModeV1.DAILY_LIMIT_ONLY;
    }
    return CircuitBreakerModeV1.NORMAL;
  }

  private static OptionalLong optional(long value) {
    return value < 0L ? OptionalLong.empty() : OptionalLong.of(value);
  }

  private static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }

  private static void requirePositive(long value, String label) {
    if (value <= 0L) {
      throw new IllegalArgumentException(label + " must be positive");
    }
  }

  private static void requireOptionalNonNegative(long value, String label) {
    if (value < -1L) {
      throw new IllegalArgumentException(label + " must be absent or non-negative");
    }
  }

  private static void requireOptionalPositive(long value, String label) {
    if (value == 0L || value < -1L) {
      throw new IllegalArgumentException(label + " must be absent or positive");
    }
  }
}
