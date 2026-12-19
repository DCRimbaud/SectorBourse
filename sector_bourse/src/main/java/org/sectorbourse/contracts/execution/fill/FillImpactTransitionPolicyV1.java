// 单次已实现成交的冲击转换版本化数学策略，不可变且带规范哈希围栏。
// 构造时校验保留率在 [0,1000000]、玩家压力上限非负，并验证 policyHash 与字段重算结果一致。
// transition 执行均值回归与玩家压力叠加：v1 使用旧线性换手压力，
// market-math-liquidity-v2 使用随累计流动性消耗自然饱和的压力曲线。
// transition 要求 tick 不早于前置状态的衰减 tick、数学版本一致、数量与基础成交量均为正，否则抛 IllegalArgumentException。
// create 静态工厂由字段自动推导规范哈希，schemaVersion 与 canonicalEncodingVersion 固定为 1。

package org.sectorbourse.contracts.execution.fill;

import java.math.BigInteger;
import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对单次已实现成交冲击转换的版本化数学策略。 */
public final class FillImpactTransitionPolicyV1 {
  /** 旧存档使用的线性冲击算法。 */
  public static final String LINEAR_MATH_VERSION = "market-math-v1";

  /** 新市场使用的每日流动性饱和冲击算法。 */
  public static final String LIQUIDITY_MATH_VERSION = "market-math-liquidity-v2";

  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final BigInteger RATIO_DENOMINATOR = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);

  private final RatePpm pressureRetentionPpm;
  private final RateBps pressurePerTurnoverBps;
  private final RateBps playerPressureCapBps;
  private final RateBps regimePressureTargetBps;
  private final String mathAlgorithmVersion;
  private final String policyHash;

  /**
   * 创建并验证一个完整策略及其声明的规范哈希。
   *
   * @param pressureRetentionPpm 单位区间内的压力保留值
   * @param pressurePerTurnoverBps 每次换手的带符号压力
   * @param playerPressureCapBps 非负玩家压力上限
   * @param regimePressureTargetBps 目标库存压力
   * @param mathAlgorithmVersion 稳定的数学标识
   * @param policyHash 小写 SHA-256 规范策略哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果字段无效或哈希不匹配
   */
  public FillImpactTransitionPolicyV1(
      RatePpm pressureRetentionPpm,
      RateBps pressurePerTurnoverBps,
      RateBps playerPressureCapBps,
      RateBps regimePressureTargetBps,
      String mathAlgorithmVersion,
      String policyHash) {
    this(
        pressureRetentionPpm,
        pressurePerTurnoverBps,
        playerPressureCapBps,
        regimePressureTargetBps,
        mathAlgorithmVersion,
        FillContractText.requireSha256(policyHash, "policyHash"),
        true);
  }

  private FillImpactTransitionPolicyV1(
      RatePpm pressureRetentionPpm,
      RateBps pressurePerTurnoverBps,
      RateBps playerPressureCapBps,
      RateBps regimePressureTargetBps,
      String mathAlgorithmVersion,
      String policyHash,
      boolean verifyHash) {
    this.pressureRetentionPpm =
        Objects.requireNonNull(pressureRetentionPpm, "pressureRetentionPpm");
    if (pressureRetentionPpm.ppm() < 0L
        || pressureRetentionPpm.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException("pressureRetentionPpm must be in [0, 1000000]");
    }
    this.pressurePerTurnoverBps =
        Objects.requireNonNull(pressurePerTurnoverBps, "pressurePerTurnoverBps");
    this.playerPressureCapBps =
        Objects.requireNonNull(playerPressureCapBps, "playerPressureCapBps");
    if (playerPressureCapBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("playerPressureCapBps must be non-negative");
    }
    this.regimePressureTargetBps =
        Objects.requireNonNull(regimePressureTargetBps, "regimePressureTargetBps");
    this.mathAlgorithmVersion =
        FillContractText.requireIdentifier(mathAlgorithmVersion, "mathAlgorithmVersion", 64);
    if (verifyHash && !FillImpactTransitionCanonicalHash.policyHash(this).equals(policyHash)) {
      throw new IllegalArgumentException("policyHash does not match the canonical policy fields");
    }
    this.policyHash = policyHash;
  }

  /**
   * 创建一个策略，其规范哈希由其字段推导得出。
   *
   * @param pressureRetentionPpm 单位区间内的压力保留值
   * @param pressurePerTurnoverBps 每次换手的带符号压力
   * @param playerPressureCapBps 非负玩家压力上限
   * @param regimePressureTargetBps 目标库存压力
   * @param mathAlgorithmVersion 稳定的数学标识
   * @return 带有重新计算哈希的不可变策略
   */
  public static FillImpactTransitionPolicyV1 create(
      RatePpm pressureRetentionPpm,
      RateBps pressurePerTurnoverBps,
      RateBps playerPressureCapBps,
      RateBps regimePressureTargetBps,
      String mathAlgorithmVersion) {
    FillImpactTransitionPolicyV1 unhashed =
        new FillImpactTransitionPolicyV1(
            pressureRetentionPpm,
            pressurePerTurnoverBps,
            playerPressureCapBps,
            regimePressureTargetBps,
            mathAlgorithmVersion,
            FillImpactTransitionCanonicalHash.zeroHash(),
            false);
    return new FillImpactTransitionPolicyV1(
        pressureRetentionPpm,
        pressurePerTurnoverBps,
        playerPressureCapBps,
        regimePressureTargetBps,
        mathAlgorithmVersion,
        FillImpactTransitionCanonicalHash.policyHash(unhashed));
  }

  /**
   * 将该策略应用于一个前置状态和已实现成交。
   *
   * @param beforeState 成交前已提交的冲击状态
   * @param side 买入或卖出方向
   * @param fillQuantity 正的已实现数量
   * @param baseVolumeAtOpen 正的基础成交量
   * @param participantInputHash 参与者输入哈希
   * @param fillId 成交标识
   * @param tick 当前非负 tick
   * @param fillSequence 预期的已提交成交序列号
   * @param realizedPermanentImpact 按方向幅度的已实现永久冲击
   * @param nextStateVersion 下一个非负状态版本
   * @return 完全推导出的下一个冲击状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数值或标识围栏无效
   */
  public ImpactState transition(
      ImpactState beforeState,
      OrderSide side,
      Quantity fillQuantity,
      Quantity baseVolumeAtOpen,
      String participantInputHash,
      String fillId,
      long tick,
      long fillSequence,
      RateBps realizedPermanentImpact,
      long nextStateVersion) {
    Objects.requireNonNull(beforeState, "beforeState");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(fillQuantity, "fillQuantity");
    Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen");
    Objects.requireNonNull(realizedPermanentImpact, "realizedPermanentImpact");
    String checkedParticipantHash =
        FillContractText.requireSha256(participantInputHash, "participantInputHash");
    String checkedFillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    if (fillQuantity.units() <= 0L || baseVolumeAtOpen.units() <= 0L) {
      throw new IllegalArgumentException("fill quantity and base volume must be positive");
    }
    if (realizedPermanentImpact.minorUnits() < 0L) {
      throw new IllegalArgumentException("realizedPermanentImpact must be non-negative");
    }
    if (!mathAlgorithmVersion.equals(beforeState.mathAlgorithmVersion())) {
      throw new IllegalArgumentException("mathAlgorithmVersion must match the before state");
    }
    if (tick < 0L || fillSequence < 0L || nextStateVersion < 0L) {
      throw new IllegalArgumentException("impact transition counters must be non-negative");
    }
    if (tick < beforeState.lastDecayTick()) {
      throw new IllegalArgumentException("impact transition tick must not precede the decay tick");
    }

    long pressureCap = beforeState.inventoryPressureCapBps().minorUnits();
    long clampedTarget = clamp(regimePressureTargetBps.minorUnits(), -pressureCap, pressureCap);
    long meanReversionRaw =
        FixedPointMath.mulDivHalfAway(
            Math.subtractExact(clampedTarget, beforeState.inventoryPressureBps().minorUnits()),
            Math.subtractExact(RatePpm.RATIO_DENOMINATOR, pressureRetentionPpm.ppm()),
            RatePpm.RATIO_DENOMINATOR);
    long signedFillUnits =
        side == OrderSide.BUY ? fillQuantity.units() : Math.negateExact(fillQuantity.units());
    long playerPressureRaw =
        playerPressureRaw(
            pressurePerTurnoverBps.minorUnits(),
            signedFillUnits,
            baseVolumeAtOpen.units(),
            beforeState.inventoryPressureBps().minorUnits(),
            mathAlgorithmVersion);
    playerPressureRaw =
        clamp(
            playerPressureRaw,
            -playerPressureCapBps.minorUnits(),
            playerPressureCapBps.minorUnits());
    long afterPressureRaw =
        clamp(
            Math.addExact(
                Math.addExact(beforeState.inventoryPressureBps().minorUnits(), meanReversionRaw),
                playerPressureRaw),
            -beforeState.inventoryPressureCapBps().minorUnits(),
            beforeState.inventoryPressureCapBps().minorUnits());
    long signedPermanentDelta =
        Math.multiplyExact(side == OrderSide.BUY ? 1L : -1L, realizedPermanentImpact.minorUnits());
    long afterPermanentRaw =
        Math.addExact(beforeState.permanentImpact().minorUnits(), signedPermanentDelta);

    return ImpactState.create(
        beforeState.schemaVersion(),
        beforeState.canonicalEncodingVersion(),
        beforeState.instrumentId(),
        RateBps.ofMinorUnits(afterPermanentRaw),
        beforeState.permanentImpactCapBps(),
        RateBps.ofMinorUnits(afterPressureRaw),
        beforeState.inventoryPressureCapBps(),
        java.util.Optional.of(checkedParticipantHash),
        java.util.Optional.of(checkedFillId),
        tick,
        fillSequence,
        mathAlgorithmVersion,
        nextStateVersion);
  }

  /**
   * 返回压力保留值。
   *
   * @return 单位区间保留值
   */
  public RatePpm pressureRetentionPpm() {
    return pressureRetentionPpm;
  }

  /**
   * 返回每次换手的压力。
   *
   * @return 带符号压力率
   */
  public RateBps pressurePerTurnoverBps() {
    return pressurePerTurnoverBps;
  }

  /**
   * 返回玩家压力上限。
   *
   * @return 非负上限
   */
  public RateBps playerPressureCapBps() {
    return playerPressureCapBps;
  }

  /**
   * 返回机制压力目标。
   *
   * @return 目标库存压力
   */
  public RateBps regimePressureTargetBps() {
    return regimePressureTargetBps;
  }

  /**
   * 返回稳定的数学标识。
   *
   * @return 数学版本
   */
  public String mathAlgorithmVersion() {
    return mathAlgorithmVersion;
  }

  /**
   * 返回规范策略哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回哈希所覆盖的策略模式版本。
   *
   * @return 固定的模式版本
   */
  public int schemaVersion() {
    return SCHEMA_VERSION;
  }

  /**
   * 返回哈希所覆盖的规范编码版本。
   *
   * @return 固定的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return CANONICAL_ENCODING_VERSION;
  }

  /** 比较每个策略字段及其规范哈希。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillImpactTransitionPolicyV1)) {
      return false;
    }
    FillImpactTransitionPolicyV1 that = (FillImpactTransitionPolicyV1) other;
    return pressureRetentionPpm.equals(that.pressureRetentionPpm)
        && pressurePerTurnoverBps.equals(that.pressurePerTurnoverBps)
        && playerPressureCapBps.equals(that.playerPressureCapBps)
        && regimePressureTargetBps.equals(that.regimePressureTargetBps)
        && mathAlgorithmVersion.equals(that.mathAlgorithmVersion)
        && policyHash.equals(that.policyHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        pressureRetentionPpm,
        pressurePerTurnoverBps,
        playerPressureCapBps,
        regimePressureTargetBps,
        mathAlgorithmVersion,
        policyHash);
  }

  private static long clamp(long value, long minimum, long maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private static long playerPressureRaw(
      long amplitudeBps,
      long signedFillUnits,
      long baseVolumeUnits,
      long currentPressureBps,
      String mathAlgorithmVersion) {
    if (!LIQUIDITY_MATH_VERSION.equals(mathAlgorithmVersion)) {
      return FixedPointMath.mulDivHalfAway(amplitudeBps, signedFillUnits, baseVolumeUnits);
    }
    long amplitude = Math.max(1L, amplitudeBps);
    long boundedCurrent = Math.max(-amplitude + 1L, Math.min(amplitude - 1L, currentPressureBps));
    BigInteger currentRatioPpm =
        BigInteger.valueOf(boundedCurrent)
            .multiply(RATIO_DENOMINATOR)
            .divide(BigInteger.valueOf(amplitude - Math.abs(boundedCurrent)));
    BigInteger fillRatioPpm =
        BigInteger.valueOf(signedFillUnits)
            .multiply(RATIO_DENOMINATOR)
            .divide(BigInteger.valueOf(baseVolumeUnits));
    BigInteger nextRatioPpm = currentRatioPpm.add(fillRatioPpm);
    BigInteger denominator = RATIO_DENOMINATOR.add(nextRatioPpm.abs());
    BigInteger magnitude =
        BigInteger.valueOf(amplitude)
            .multiply(nextRatioPpm.abs())
            .add(denominator.shiftRight(1))
            .divide(denominator)
            .min(BigInteger.valueOf(amplitude));
    long nextPressure =
        nextRatioPpm.signum() < 0
            ? Math.negateExact(magnitude.longValueExact())
            : magnitude.longValueExact();
    return Math.subtractExact(nextPressure, currentPressureBps);
  }
}
