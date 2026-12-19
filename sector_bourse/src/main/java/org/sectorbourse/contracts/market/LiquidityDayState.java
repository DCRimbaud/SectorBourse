// 不可变的每日流动性预算、分配与消耗状态，构造时校验并派生规范哈希。
// 维护每 tick 累计预算、每 tick 预算与消耗列表，tickCursor 指向下一个未处理 tick。
// 校验预算代数：tickBudget 不超过 dailyPlayerBudget，消耗不超过预算，运算溢出抛 ArithmeticException。
// withProgress 推进游标与消耗，当消耗列表未替换时复用原不可变列表走快速路径。
// 策略与输入哈希必须为非创世哈希引用，stateVersion 单调非负。

package org.sectorbourse.contracts.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 不可变的每日流动性预算、分配与消耗状态。 */
public final class LiquidityDayState {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final String generationId;
  private final long liquidityPolicyVersion;
  private final String liquidityPolicyHash;
  private final String participantOpenInputId;
  private final String participantOpenInputHash;
  private final Quantity baseVolumeAtOpen;
  private final int ticksPerDay;
  private final long tickAllocationPolicyVersion;
  private final String tickAllocationPolicyHash;
  private final List<Quantity> tickCumulativeBudget;
  private final List<Quantity> tickBudget;
  private final String tickAllocationCurveHash;
  private final RatePpm effectivePlayerParticipationPpm;
  private final Quantity dailyPlayerBudget;
  private final Quantity dailyPlayerConsumed;
  private final List<Quantity> tickConsumed;
  private final long tickCursor;
  private final long lastCommittedFillSeq;
  private final long stateVersion;
  private final String liquidityDayStateHash;

  private LiquidityDayState(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      long liquidityPolicyVersion,
      String liquidityPolicyHash,
      String participantOpenInputId,
      String participantOpenInputHash,
      Quantity baseVolumeAtOpen,
      int ticksPerDay,
      long tickAllocationPolicyVersion,
      String tickAllocationPolicyHash,
      List<Quantity> tickCumulativeBudget,
      List<Quantity> tickBudget,
      String tickAllocationCurveHash,
      RatePpm effectivePlayerParticipationPpm,
      Quantity dailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      List<Quantity> tickConsumed,
      long tickCursor,
      long lastCommittedFillSeq,
      long stateVersion,
      boolean reuseImmutableQuantities) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    requireNonNegative(dayId, "dayId");
    requireNonNegative(liquidityPolicyVersion, "liquidityPolicyVersion");
    requireNonNegative(tickAllocationPolicyVersion, "tickAllocationPolicyVersion");
    requireNonNegative(tickCursor, "tickCursor");
    requireNonNegative(lastCommittedFillSeq, "lastCommittedFillSeq");
    requireNonNegative(stateVersion, "stateVersion");
    if (ticksPerDay <= 0) {
      throw new IllegalArgumentException("ticksPerDay must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = MarketContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.generationId = MarketContractText.requireGenerationId(generationId, "generationId");
    this.liquidityPolicyVersion = liquidityPolicyVersion;
    this.liquidityPolicyHash =
        MarketSnapshotHashes.requireNonGenesisHashRef(liquidityPolicyHash, "liquidityPolicyHash");
    this.participantOpenInputId =
        MarketContractText.requireStableId(participantOpenInputId, "participantOpenInputId");
    this.participantOpenInputHash =
        MarketSnapshotHashes.requireNonGenesisHashRef(
            participantOpenInputHash, "participantOpenInputHash");
    this.baseVolumeAtOpen = Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen");
    this.ticksPerDay = ticksPerDay;
    this.tickAllocationPolicyVersion = tickAllocationPolicyVersion;
    this.tickAllocationPolicyHash =
        MarketSnapshotHashes.requireNonGenesisHashRef(
            tickAllocationPolicyHash, "tickAllocationPolicyHash");
    this.tickCumulativeBudget =
        reuseImmutableQuantities
            ? tickCumulativeBudget
            : immutableQuantities(tickCumulativeBudget, "tickCumulativeBudget");
    this.tickBudget =
        reuseImmutableQuantities ? tickBudget : immutableQuantities(tickBudget, "tickBudget");
    this.tickAllocationCurveHash =
        MarketSnapshotHashes.requireNonGenesisHashRef(
            tickAllocationCurveHash, "tickAllocationCurveHash");
    this.effectivePlayerParticipationPpm =
        requireUnitInterval(effectivePlayerParticipationPpm, "effectivePlayerParticipationPpm");
    this.dailyPlayerBudget = Objects.requireNonNull(dailyPlayerBudget, "dailyPlayerBudget");
    this.dailyPlayerConsumed = Objects.requireNonNull(dailyPlayerConsumed, "dailyPlayerConsumed");
    this.tickConsumed =
        reuseImmutableQuantities ? tickConsumed : immutableQuantities(tickConsumed, "tickConsumed");
    this.tickCursor = tickCursor;
    this.lastCommittedFillSeq = lastCommittedFillSeq;
    this.stateVersion = stateVersion;
    validateAlgebra();
    this.liquidityDayStateHash = CanonicalMarketHash.liquidityDayState(this);
  }

  /**
   * 创建一个经过校验的每日流动性状态。
   *
   * @param schemaVersion 模式版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范化的合约标识
   * @param dayId 非负的日标识
   * @param generationId 十位数的代际标识
   * @param liquidityPolicyVersion 非负的流动性策略版本
   * @param liquidityPolicyHash 非创世的流动性策略哈希
   * @param participantOpenInputId 稳定的参与者开仓输入标识
   * @param participantOpenInputHash 非创世的参与者开仓输入哈希
   * @param baseVolumeAtOpen 非负的冻结开盘基础数量
   * @param ticksPerDay 正的 tick 数量
   * @param tickAllocationPolicyVersion 非负的不透明策略版本
   * @param tickAllocationPolicyHash 非创世的不透明策略哈希
   * @param tickCumulativeBudget 每个 tick 的累计预算
   * @param tickBudget 每个 tick 的预算
   * @param tickAllocationCurveHash 非创世的不透明曲线哈希
   * @param effectivePlayerParticipationPpm 单位区间内的参与度
   * @param dailyPlayerBudget 非负的每日预算
   * @param dailyPlayerConsumed 非负的已消耗每日预算
   * @param tickConsumed 每个 tick 的已消耗预算
   * @param tickCursor 下一个未处理的 tick，从 0 到 {@code ticksPerDay}
   * @param lastCommittedFillSeq 非负的最后成交序号
   * @param stateVersion 非负的状态版本
   * @return 带有派生哈希的不可变日状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段或校验的 DayState 等式无效
   * @throws ArithmeticException 如果校验的预算代数运算溢出有符号 long
   */
  public static LiquidityDayState create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      long liquidityPolicyVersion,
      String liquidityPolicyHash,
      String participantOpenInputId,
      String participantOpenInputHash,
      Quantity baseVolumeAtOpen,
      int ticksPerDay,
      long tickAllocationPolicyVersion,
      String tickAllocationPolicyHash,
      List<Quantity> tickCumulativeBudget,
      List<Quantity> tickBudget,
      String tickAllocationCurveHash,
      RatePpm effectivePlayerParticipationPpm,
      Quantity dailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      List<Quantity> tickConsumed,
      long tickCursor,
      long lastCommittedFillSeq,
      long stateVersion) {
    return new LiquidityDayState(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        generationId,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        participantOpenInputId,
        participantOpenInputHash,
        baseVolumeAtOpen,
        ticksPerDay,
        tickAllocationPolicyVersion,
        tickAllocationPolicyHash,
        tickCumulativeBudget,
        tickBudget,
        tickAllocationCurveHash,
        effectivePlayerParticipationPpm,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        tickConsumed,
        tickCursor,
        lastCommittedFillSeq,
        stateVersion,
        false);
  }

  /**
   * 返回一个游标和消耗已推进的新状态，同时安全地共享此状态的 不可变数量列表。
   *
   * <p>仅当 {@code tickConsumed} 正是此状态拥有的列表时才走快速路径。 任何替换列表都会通过常规的防御性拷贝构造器处理。
   *
   * @param dailyPlayerConsumed 非负的已消耗每日预算
   * @param tickConsumed 每个 tick 的已消耗预算
   * @param tickCursor 下一个未处理的 tick，从 0 到 {@code ticksPerDay}
   * @param lastCommittedFillSeq 非负的最后成交序号
   * @param stateVersion 非负的状态版本
   * @return 带有派生哈希的不可变派生日状态
   */
  public LiquidityDayState withProgress(
      Quantity dailyPlayerConsumed,
      List<Quantity> tickConsumed,
      long tickCursor,
      long lastCommittedFillSeq,
      long stateVersion) {
    Objects.requireNonNull(dailyPlayerConsumed, "dailyPlayerConsumed");
    Objects.requireNonNull(tickConsumed, "tickConsumed");
    if (tickConsumed != this.tickConsumed) {
      return create(
          schemaVersion,
          canonicalEncodingVersion,
          instrumentId,
          dayId,
          generationId,
          liquidityPolicyVersion,
          liquidityPolicyHash,
          participantOpenInputId,
          participantOpenInputHash,
          baseVolumeAtOpen,
          ticksPerDay,
          tickAllocationPolicyVersion,
          tickAllocationPolicyHash,
          tickCumulativeBudget,
          tickBudget,
          tickAllocationCurveHash,
          effectivePlayerParticipationPpm,
          dailyPlayerBudget,
          dailyPlayerConsumed,
          tickConsumed,
          tickCursor,
          lastCommittedFillSeq,
          stateVersion);
    }
    return new LiquidityDayState(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        generationId,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        participantOpenInputId,
        participantOpenInputHash,
        baseVolumeAtOpen,
        ticksPerDay,
        tickAllocationPolicyVersion,
        tickAllocationPolicyHash,
        tickCumulativeBudget,
        tickBudget,
        tickAllocationCurveHash,
        effectivePlayerParticipationPpm,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        tickConsumed,
        tickCursor,
        lastCommittedFillSeq,
        stateVersion,
        true);
  }

  /**
   * 返回一个游标已推进且每个 tick 消耗不变的新状态。
   *
   * <p>当前不可变的消耗列表被复用，不会创建另一个防御性拷贝。
   *
   * @param dailyPlayerConsumed 非负的已消耗每日预算
   * @param tickCursor 下一个未处理的 tick，从 0 到 {@code ticksPerDay}
   * @param lastCommittedFillSeq 非负的最后成交序号
   * @param stateVersion 非负的状态版本
   * @return 带有派生哈希的不可变派生日状态
   */
  public LiquidityDayState withProgress(
      Quantity dailyPlayerConsumed, long tickCursor, long lastCommittedFillSeq, long stateVersion) {
    return withProgress(
        dailyPlayerConsumed, tickConsumed, tickCursor, lastCommittedFillSeq, stateVersion);
  }

  /**
   * 返回模式版本。
   *
   * @return 固定的模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 固定的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回规范化的合约标识。
   *
   * @return 合约标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回日标识。
   *
   * @return 非负的日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回代际标识。
   *
   * @return 十位数的代际 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回流动性策略版本。
   *
   * @return 非负的版本
   */
  public long liquidityPolicyVersion() {
    return liquidityPolicyVersion;
  }

  /**
   * 返回流动性策略哈希。
   *
   * @return 非创世的哈希
   */
  public String liquidityPolicyHash() {
    return liquidityPolicyHash;
  }

  /**
   * 返回参与者开仓输入标识。
   *
   * @return 稳定的 ID
   */
  public String participantOpenInputId() {
    return participantOpenInputId;
  }

  /**
   * 返回参与者开仓输入哈希。
   *
   * @return 非创世的哈希
   */
  public String participantOpenInputHash() {
    return participantOpenInputHash;
  }

  /**
   * 返回冻结的开盘基础数量。
   *
   * @return 非负的数量
   */
  public Quantity baseVolumeAtOpen() {
    return baseVolumeAtOpen;
  }

  /**
   * 返回当日的 tick 数量。
   *
   * @return 正的 tick 数量
   */
  public int ticksPerDay() {
    return ticksPerDay;
  }

  /**
   * 返回不透明的 tick 分配策略版本。
   *
   * @return 非负的版本
   */
  public long tickAllocationPolicyVersion() {
    return tickAllocationPolicyVersion;
  }

  /**
   * 返回不透明的 tick 分配策略哈希。
   *
   * @return 非创世的哈希
   */
  public String tickAllocationPolicyHash() {
    return tickAllocationPolicyHash;
  }

  /**
   * 返回不可变的累计 tick 预算列表。
   *
   * @return 不可修改的数量列表
   */
  public List<Quantity> tickCumulativeBudget() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(tickCumulativeBudget));
  }

  /**
   * 返回不可变的每个 tick 预算列表。
   *
   * @return 不可修改的数量列表
   */
  public List<Quantity> tickBudget() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(tickBudget));
  }

  /**
   * 返回不透明的 tick 分配曲线哈希。
   *
   * @return 非创世的哈希
   */
  public String tickAllocationCurveHash() {
    return tickAllocationCurveHash;
  }

  /**
   * 返回有效的玩家参与度。
   *
   * @return 单位区间内的参与度
   */
  public RatePpm effectivePlayerParticipationPpm() {
    return effectivePlayerParticipationPpm;
  }

  /**
   * 返回玩家的每日预算。
   *
   * @return 非负的数量
   */
  public Quantity dailyPlayerBudget() {
    return dailyPlayerBudget;
  }

  /**
   * 返回已消耗的玩家每日预算。
   *
   * @return 非负的数量
   */
  public Quantity dailyPlayerConsumed() {
    return dailyPlayerConsumed;
  }

  /**
   * 返回不可变的每个 tick 已消耗列表。
   *
   * @return 不可修改的数量列表
   */
  public List<Quantity> tickConsumed() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(tickConsumed));
  }

  /**
   * 返回下一个未处理的 tick。
   *
   * @return 从 0 到 {@code ticksPerDay} 的游标
   */
  public long tickCursor() {
    return tickCursor;
  }

  /**
   * 返回最后提交的成交序号。
   *
   * @return 非负的序号
   */
  public long lastCommittedFillSeq() {
    return lastCommittedFillSeq;
  }

  /**
   * 返回状态版本。
   *
   * @return 非负的版本
   */
  public long stateVersion() {
    return stateVersion;
  }

  /**
   * 返回派生的每日流动性状态哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String liquidityDayStateHash() {
    return liquidityDayStateHash;
  }

  List<Quantity> rawTickCumulativeBudget() {
    return tickCumulativeBudget;
  }

  List<Quantity> rawTickBudget() {
    return tickBudget;
  }

  List<Quantity> rawTickConsumed() {
    return tickConsumed;
  }

  /**
   * 比较每个规范字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LiquidityDayState)) {
      return false;
    }
    LiquidityDayState that = (LiquidityDayState) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && liquidityPolicyVersion == that.liquidityPolicyVersion
        && ticksPerDay == that.ticksPerDay
        && tickAllocationPolicyVersion == that.tickAllocationPolicyVersion
        && tickCursor == that.tickCursor
        && lastCommittedFillSeq == that.lastCommittedFillSeq
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
        && generationId.equals(that.generationId)
        && liquidityPolicyHash.equals(that.liquidityPolicyHash)
        && participantOpenInputId.equals(that.participantOpenInputId)
        && participantOpenInputHash.equals(that.participantOpenInputHash)
        && baseVolumeAtOpen.equals(that.baseVolumeAtOpen)
        && tickAllocationPolicyHash.equals(that.tickAllocationPolicyHash)
        && tickCumulativeBudget.equals(that.tickCumulativeBudget)
        && tickBudget.equals(that.tickBudget)
        && tickAllocationCurveHash.equals(that.tickAllocationCurveHash)
        && effectivePlayerParticipationPpm.equals(that.effectivePlayerParticipationPpm)
        && dailyPlayerBudget.equals(that.dailyPlayerBudget)
        && dailyPlayerConsumed.equals(that.dailyPlayerConsumed)
        && tickConsumed.equals(that.tickConsumed);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        generationId,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        participantOpenInputId,
        participantOpenInputHash,
        baseVolumeAtOpen,
        ticksPerDay,
        tickAllocationPolicyVersion,
        tickAllocationPolicyHash,
        tickCumulativeBudget,
        tickBudget,
        tickAllocationCurveHash,
        effectivePlayerParticipationPpm,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        tickConsumed,
        tickCursor,
        lastCommittedFillSeq,
        stateVersion);
  }

  private void validateAlgebra() {
    int count = tickCumulativeBudget.size();
    if (tickBudget.size() != count || tickConsumed.size() != count) {
      throw new IllegalArgumentException("tick budget lists must have equal lengths");
    }
    if (count != ticksPerDay) {
      throw new IllegalArgumentException("tick budget list lengths must equal ticksPerDay");
    }
    if (tickCursor < 0L || tickCursor > (long) ticksPerDay) {
      throw new IllegalArgumentException("tickCursor must be in [0, ticksPerDay]");
    }
    long previousCumulative = 0L;
    long budgetTotal = 0L;
    long consumedTotal = 0L;
    for (int index = 0; index < count; index++) {
      long cumulative = tickCumulativeBudget.get(index).units();
      long budget = tickBudget.get(index).units();
      long consumed = tickConsumed.get(index).units();
      if (index > 0 && cumulative < previousCumulative) {
        throw new IllegalArgumentException("tickCumulativeBudget must be non-decreasing");
      }
      long expectedBudget =
          index == 0 ? cumulative : FixedPointMath.checkedSubtract(cumulative, previousCumulative);
      if (budget != expectedBudget) {
        throw new IllegalArgumentException(
            "tickBudget must be the adjacent cumulative-budget difference");
      }
      if (consumed > budget) {
        throw new IllegalArgumentException("tickConsumed must not exceed tickBudget");
      }
      if ((long) index >= tickCursor && consumed != 0L) {
        throw new IllegalArgumentException("tickConsumed must be zero at and after tickCursor");
      }
      budgetTotal = FixedPointMath.checkedAdd(budgetTotal, budget);
      consumedTotal = FixedPointMath.checkedAdd(consumedTotal, consumed);
      previousCumulative = cumulative;
    }
    long dailyBudget = dailyPlayerBudget.units();
    long dailyConsumed = dailyPlayerConsumed.units();
    if (budgetTotal != dailyBudget) {
      throw new IllegalArgumentException("tickBudget sum must equal dailyPlayerBudget");
    }
    if (previousCumulative != dailyBudget) {
      throw new IllegalArgumentException("last cumulative budget must equal dailyPlayerBudget");
    }
    if (dailyBudget > baseVolumeAtOpen.units()) {
      throw new IllegalArgumentException("dailyPlayerBudget must not exceed baseVolumeAtOpen");
    }
    if (consumedTotal != dailyConsumed) {
      throw new IllegalArgumentException("tickConsumed sum must equal dailyPlayerConsumed");
    }
    if (dailyConsumed > dailyBudget) {
      throw new IllegalArgumentException("dailyPlayerConsumed must not exceed dailyPlayerBudget");
    }
  }

  private static List<Quantity> immutableQuantities(List<Quantity> values, String label) {
    Objects.requireNonNull(values, label);
    List<Quantity> copied = new ArrayList<Quantity>(values.size());
    for (Quantity value : values) {
      copied.add(Objects.requireNonNull(value, label + " element"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static RatePpm requireUnitInterval(RatePpm value, String label) {
    Objects.requireNonNull(value, label);
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(label + " must be in [0, 1000000]");
    }
    return value;
  }

  private static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }
}
