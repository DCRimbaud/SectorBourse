// 离线市场日内保持不变的不可变 tick 策略契约，含每日 tick 数上限 96 的边界。
// 构造时校验 schema 与规范编码版本必须等于当前市场版本、版本号非负、ticksPerDay 在 [1,96]、tick 时长为正、策略 ID 匹配稳定 ID 正则。
// 持有分配策略与分配曲线的非创世哈希承诺，并在构造时派生规范策略哈希 policyHash。
// equals/hashCode 覆盖全部规范字段，哈希引用按值比较。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 不可变的 tick 策略，在一个离线市场日的完整时长内保持不变。 */
public final class OfflineTickPolicyV1 {
  /** 一个离线市场日内允许的最大有序 tick 数量。 */
  public static final int MAX_TICKS_PER_DAY = 96;

  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String policyId;
  private final long policyVersion;
  private final int ticksPerDay;
  private final int tickDurationGameMinutes;
  private final long tickAllocationPolicyVersion;
  private final NonGenesisHashRefV1 tickAllocationPolicyHash;
  private final NonGenesisHashRefV1 tickAllocationCurveHash;
  private final NonGenesisHashRefV1 policyHash;

  private OfflineTickPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String policyId,
      long policyVersion,
      int ticksPerDay,
      int tickDurationGameMinutes,
      long tickAllocationPolicyVersion,
      NonGenesisHashRefV1 tickAllocationPolicyHash,
      NonGenesisHashRefV1 tickAllocationCurveHash) {
    requireVersions(schemaVersion, canonicalEncodingVersion);
    requireNonNegative(policyVersion, "policyVersion");
    requireNonNegative(tickAllocationPolicyVersion, "tickAllocationPolicyVersion");
    if (ticksPerDay < 1 || ticksPerDay > MAX_TICKS_PER_DAY) {
      throw new IllegalArgumentException("ticksPerDay must be in [1, 96]");
    }
    if (tickDurationGameMinutes <= 0) {
      throw new IllegalArgumentException("tickDurationGameMinutes must be positive");
    }

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.policyId = requireStableId(policyId, "policyId");
    this.policyVersion = policyVersion;
    this.ticksPerDay = ticksPerDay;
    this.tickDurationGameMinutes = tickDurationGameMinutes;
    this.tickAllocationPolicyVersion = tickAllocationPolicyVersion;
    this.tickAllocationPolicyHash =
        Objects.requireNonNull(tickAllocationPolicyHash, "tickAllocationPolicyHash");
    this.tickAllocationCurveHash =
        Objects.requireNonNull(tickAllocationCurveHash, "tickAllocationCurveHash");
    this.policyHash = OfflineCanonicalHash.offlineTickPolicy(this);
  }

  /**
   * 创建经过校验的不可变 tick 策略，并派生其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param policyId 通用稳定策略标识符
   * @param policyVersion 非负策略版本
   * @param ticksPerDay tick 数量，取值范围为 {@code [1, 96]}
   * @param tickDurationGameMinutes 以游戏分钟计的正数 tick 时长
   * @param tickAllocationPolicyVersion 非负分配策略版本
   * @param tickAllocationPolicyHash 非创世分配策略承诺
   * @param tickAllocationCurveHash 非创世分配曲线承诺
   * @return 带有派生规范哈希的不可变 tick 策略
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本为负或违反数值边界
   */
  public static OfflineTickPolicyV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String policyId,
      long policyVersion,
      int ticksPerDay,
      int tickDurationGameMinutes,
      long tickAllocationPolicyVersion,
      NonGenesisHashRefV1 tickAllocationPolicyHash,
      NonGenesisHashRefV1 tickAllocationCurveHash) {
    return new OfflineTickPolicyV1(
        schemaVersion,
        canonicalEncodingVersion,
        policyId,
        policyVersion,
        ticksPerDay,
        tickDurationGameMinutes,
        tickAllocationPolicyVersion,
        tickAllocationPolicyHash,
        tickAllocationCurveHash);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前市场 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定策略标识符。
   *
   * @return 通用稳定策略 ID
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回策略版本。
   *
   * @return 非负策略版本
   */
  public long policyVersion() {
    return policyVersion;
  }

  /**
   * 返回一个市场日内的有序 tick 数量。
   *
   * @return tick 数量，取值范围为 {@code [1, 96]}
   */
  public int ticksPerDay() {
    return ticksPerDay;
  }

  /**
   * 返回一个 tick 的时长（以游戏分钟计）。
   *
   * @return 以游戏分钟计的正数时长
   */
  public int tickDurationGameMinutes() {
    return tickDurationGameMinutes;
  }

  /**
   * 返回分配策略版本。
   *
   * @return 非负分配策略版本
   */
  public long tickAllocationPolicyVersion() {
    return tickAllocationPolicyVersion;
  }

  /**
   * 返回非创世分配策略承诺。
   *
   * @return 不可变的非创世哈希引用
   */
  public NonGenesisHashRefV1 tickAllocationPolicyHash() {
    return tickAllocationPolicyHash;
  }

  /**
   * 返回非创世分配曲线承诺。
   *
   * @return 不可变的非创世哈希引用
   */
  public NonGenesisHashRefV1 tickAllocationCurveHash() {
    return tickAllocationCurveHash;
  }

  /**
   * 返回派生的规范策略哈希。
   *
   * @return 非创世规范策略哈希
   */
  public NonGenesisHashRefV1 policyHash() {
    return policyHash;
  }

  /**
   * 比较每一个规范策略字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineTickPolicyV1)) {
      return false;
    }
    OfflineTickPolicyV1 that = (OfflineTickPolicyV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && policyVersion == that.policyVersion
        && ticksPerDay == that.ticksPerDay
        && tickDurationGameMinutes == that.tickDurationGameMinutes
        && tickAllocationPolicyVersion == that.tickAllocationPolicyVersion
        && policyId.equals(that.policyId)
        && tickAllocationPolicyHash.value().equals(that.tickAllocationPolicyHash.value())
        && tickAllocationCurveHash.value().equals(that.tickAllocationCurveHash.value())
        && policyHash.value().equals(that.policyHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存内哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        policyId,
        policyVersion,
        ticksPerDay,
        tickDurationGameMinutes,
        tickAllocationPolicyVersion,
        tickAllocationPolicyHash.value(),
        tickAllocationCurveHash.value(),
        policyHash.value());
  }

  private static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical generic stable ID");
    }
    return value;
  }

  private static void requireVersions(int schemaVersion, int canonicalEncodingVersion) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
  }

  private static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }
}
