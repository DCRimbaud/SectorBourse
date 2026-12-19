// 单次已实现成交的冲击转换版本化策略值对象，不可变且带规范哈希围栏。
// 构造时校验保留率在 [0,1000000]、玩家压力上限非负，并验证 policyHash 与字段重算结果一致。
// 物理状态转移由 Rust ABI108 的单一冲击数学执行；本类只承载冻结策略字段和规范哈希校验。
// create 静态工厂由字段自动推导规范哈希，schemaVersion 与 canonicalEncodingVersion 固定为 1。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对单次已实现成交冲击转换的版本化策略值对象。 */
public final class FillImpactTransitionPolicyV1 {
  /** 旧存档使用的线性冲击算法。 */
  public static final String LINEAR_MATH_VERSION = "market-math-v1";

  /** 新市场使用的每日流动性饱和冲击算法。 */
  public static final String LIQUIDITY_MATH_VERSION = "market-math-liquidity-v2";

  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;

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
}
