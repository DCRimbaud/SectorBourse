// 不可变的版本化 tick 分配策略，携带品种、游戏日、生成标识与确定性种子。
// 仅接受 schema/编码版本 1、ticksPerDay 在 [1,1024]、tickShareFactor 在单位区间内，
// 且 cdfAlgorithmVersion 必须等于冻结的 sha256-tilt-cdf-v1。
// 构造时通过 CanonicalTickAllocationHash 派生 policyHash；equals 比较除哈希外的全部规范字段。

package org.sectorbourse.contracts.market.allocation;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变的版本化策略，生成一条确定性的 tick 分配曲线。 */
public final class TickAllocationPolicyV1 {
  /** 基于 SHA-256 的冻结倾斜 CDF 算法标识。 */
  public static final String SUPPORTED_CDF_ALGORITHM_VERSION = "sha256-tilt-cdf-v1";

  /** 单个回放日内可接受的最大 tick 数。 */
  public static final int MAX_TICKS_PER_DAY = 1024;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final String generationId;
  private final int ticksPerDay;
  private final long tickAllocationPolicyVersion;
  private final String cdfAlgorithmVersion;
  private final long seed;
  private final RatePpm tickShareFactor;
  private final String policyHash;

  private TickAllocationPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      int ticksPerDay,
      long tickAllocationPolicyVersion,
      String cdfAlgorithmVersion,
      long seed,
      RatePpm tickShareFactor) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    requireNonNegative(dayId, "dayId");
    requireNonNegative(tickAllocationPolicyVersion, "tickAllocationPolicyVersion");
    if (ticksPerDay <= 0 || ticksPerDay > MAX_TICKS_PER_DAY) {
      throw new IllegalArgumentException("ticksPerDay must be in [1, 1024]");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId =
        TickAllocationContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.generationId =
        TickAllocationContractText.requireGenerationId(generationId, "generationId");
    this.ticksPerDay = ticksPerDay;
    this.tickAllocationPolicyVersion = tickAllocationPolicyVersion;
    this.cdfAlgorithmVersion =
        TickAllocationContractText.requireStableId(cdfAlgorithmVersion, "cdfAlgorithmVersion");
    if (!SUPPORTED_CDF_ALGORITHM_VERSION.equals(this.cdfAlgorithmVersion)) {
      throw new IllegalArgumentException("unsupported cdfAlgorithmVersion");
    }
    this.seed = seed;
    this.tickShareFactor = requireUnitInterval(tickShareFactor, "tickShareFactor");
    this.policyHash = CanonicalTickAllocationHash.policy(this);
  }

  /**
   * 创建一个确定性的 tick 分配策略。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范品种标识
   * @param dayId 非负游戏日
   * @param generationId 十位数的生成标识
   * @param ticksPerDay 不超过 1024 的正 tick 数
   * @param tickAllocationPolicyVersion 非负策略版本
   * @param cdfAlgorithmVersion 受支持的 CDF 算法标识
   * @param seed 完整的带符号确定性种子
   * @param tickShareFactor 单位区间内的分布整形因子
   * @return 带有派生哈希的不可变策略
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段或算法标识无效
   */
  public static TickAllocationPolicyV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      int ticksPerDay,
      long tickAllocationPolicyVersion,
      String cdfAlgorithmVersion,
      long seed,
      RatePpm tickShareFactor) {
    return new TickAllocationPolicyV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        generationId,
        ticksPerDay,
        tickAllocationPolicyVersion,
        cdfAlgorithmVersion,
        seed,
        tickShareFactor);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 固定的 schema 版本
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
   * 返回规范品种标识。
   *
   * @return 品种标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回游戏日。
   *
   * @return 非负游戏日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回生成标识。
   *
   * @return 十位数的生成标识
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回当日的 tick 数量。
   *
   * @return 正 tick 数
   */
  public int ticksPerDay() {
    return ticksPerDay;
  }

  /**
   * 返回分配策略版本。
   *
   * @return 非负策略版本
   */
  public long tickAllocationPolicyVersion() {
    return tickAllocationPolicyVersion;
  }

  /**
   * 返回冻结的 CDF 算法标识。
   *
   * @return 受支持的算法标识
   */
  public String cdfAlgorithmVersion() {
    return cdfAlgorithmVersion;
  }

  /**
   * 返回完整的带符号确定性种子。
   *
   * @return 确定性种子
   */
  public long seed() {
    return seed;
  }

  /**
   * 返回分布整形因子。
   *
   * @return 单位区间内的 ppm 因子
   */
  public RatePpm tickShareFactor() {
    return tickShareFactor;
  }

  /**
   * 返回派生的规范策略哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 比较除内存中哈希之外的每个规范字段。
   *
   * @param other 候选对象
   * @return 当每个规范字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TickAllocationPolicyV1)) {
      return false;
    }
    TickAllocationPolicyV1 that = (TickAllocationPolicyV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && ticksPerDay == that.ticksPerDay
        && tickAllocationPolicyVersion == that.tickAllocationPolicyVersion
        && seed == that.seed
        && instrumentId.equals(that.instrumentId)
        && generationId.equals(that.generationId)
        && cdfAlgorithmVersion.equals(that.cdfAlgorithmVersion)
        && tickShareFactor.equals(that.tickShareFactor);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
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
        ticksPerDay,
        tickAllocationPolicyVersion,
        cdfAlgorithmVersion,
        seed,
        tickShareFactor);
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
