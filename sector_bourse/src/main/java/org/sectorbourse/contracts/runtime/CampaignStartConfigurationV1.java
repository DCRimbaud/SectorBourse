/*
 * 职责：承载 Rust 已校验并规范编码的战役开局冻结配置只读字段，不计算摘要或重新执行领域校验。
 * 边界：只接受 Rust 严格 wire 投影出的字段、版本化二进制快照与摘要，不读取设置、游戏 API 或持久化。
 * 失败语义：缺失字段或空摘要拒绝构造；范围、枚举与摘要一致性由 Rust 在边界侧 fail closed。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** 随存档冻结的开局配置及其 Rust 计算的规范摘要。 */
public final class CampaignStartConfigurationV1 {
  /** 当前开局配置 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  private final int ticksPerDay;
  private final long boardLotSize;
  private final long bootstrapSharesOutstandingUnits;
  private final Price bootstrapFallbackPrice;
  private final boolean multiInstrumentEnabled;
  private final int maximumInstrumentCount;
  private final EconomyCompanyProjectionPolicyV1 companyProjectionPolicy;
  private final String valuationPolicyVersion;
  private final long minimumMarketCapCredits;
  private final long maximumMarketCapCredits;
  private final String valuationPolicyHash;
  private final String configurationHash;
  private final byte[] canonicalSnapshot;

  private CampaignStartConfigurationV1(
      int ticksPerDay,
      long boardLotSize,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      boolean multiInstrumentEnabled,
      int maximumInstrumentCount,
      EconomyCompanyProjectionPolicyV1 companyProjectionPolicy,
      String valuationPolicyVersion,
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      String valuationPolicyHash,
      String configurationHash,
      byte[] canonicalSnapshot) {
    this.ticksPerDay = ticksPerDay;
    this.boardLotSize = boardLotSize;
    this.bootstrapSharesOutstandingUnits = bootstrapSharesOutstandingUnits;
    this.bootstrapFallbackPrice =
        Objects.requireNonNull(bootstrapFallbackPrice, "bootstrapFallbackPrice");
    this.multiInstrumentEnabled = multiInstrumentEnabled;
    this.maximumInstrumentCount = maximumInstrumentCount;
    this.companyProjectionPolicy =
        Objects.requireNonNull(companyProjectionPolicy, "companyProjectionPolicy");
    this.valuationPolicyVersion = requirePresent(valuationPolicyVersion, "valuationPolicyVersion");
    this.minimumMarketCapCredits = minimumMarketCapCredits;
    this.maximumMarketCapCredits = maximumMarketCapCredits;
    this.valuationPolicyHash = requirePresent(valuationPolicyHash, "valuationPolicyHash");
    this.configurationHash = requirePresent(configurationHash, "configurationHash");
    Objects.requireNonNull(canonicalSnapshot, "canonicalSnapshot");
    if (canonicalSnapshot.length == 0) {
      throw new IllegalArgumentException("canonicalSnapshot must not be empty");
    }
    this.canonicalSnapshot = canonicalSnapshot.clone();
  }

  /**
   * 从 Rust 已校验的严格 wire 字段与规范编码构造只读配置。
   *
   * @param ticksPerDay 每游戏日同步 tick 数
   * @param boardLotSize 每手股数
   * @param bootstrapSharesOutstandingUnits bootstrap 股本单位
   * @param bootstrapFallbackPrice 无 mark 时的回退价
   * @param multiInstrumentEnabled 是否启用多市场通道
   * @param maximumInstrumentCount 开局市场范围上限
   * @param companyProjectionPolicy 公司纳入与资格策略
   * @param valuationPolicyVersion 已核对的估值模型版本
   * @param minimumMarketCapCredits 模型市值下限
   * @param maximumMarketCapCredits 模型市值上限
   * @param valuationPolicyHash 已核对的估值模型规范哈希
   * @param configurationHash Rust 计算的配置规范哈希
   * @param canonicalSnapshot Rust 生成的版本化二进制快照
   * @return 不可变且只可转发回 Rust 的已校验配置
   */
  public static CampaignStartConfigurationV1 fromRustValidated(
      int ticksPerDay,
      long boardLotSize,
      long bootstrapSharesOutstandingUnits,
      Price bootstrapFallbackPrice,
      boolean multiInstrumentEnabled,
      int maximumInstrumentCount,
      EconomyCompanyProjectionPolicyV1 companyProjectionPolicy,
      String valuationPolicyVersion,
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      String valuationPolicyHash,
      String configurationHash,
      byte[] canonicalSnapshot) {
    return new CampaignStartConfigurationV1(
        ticksPerDay,
        boardLotSize,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        multiInstrumentEnabled,
        maximumInstrumentCount,
        companyProjectionPolicy,
        valuationPolicyVersion,
        minimumMarketCapCredits,
        maximumMarketCapCredits,
        valuationPolicyHash,
        configurationHash,
        canonicalSnapshot);
  }

  /** 返回每游戏日同步 tick 数。 */
  public int ticksPerDay() {
    return ticksPerDay;
  }

  /** 返回每手股数。 */
  public long boardLotSize() {
    return boardLotSize;
  }

  /** 返回 bootstrap 股本单位。 */
  public long bootstrapSharesOutstandingUnits() {
    return bootstrapSharesOutstandingUnits;
  }

  /** 返回无 mark 时的定点回退价。 */
  public Price bootstrapFallbackPrice() {
    return bootstrapFallbackPrice;
  }

  /** 返回是否启用多市场通道。 */
  public boolean multiInstrumentEnabled() {
    return multiInstrumentEnabled;
  }

  /** 返回开局市场范围上限。 */
  public int maximumInstrumentCount() {
    return maximumInstrumentCount;
  }

  /** 返回公司纳入策略。 */
  public EconomyCompanyProjectionPolicyV1 companyProjectionPolicy() {
    return companyProjectionPolicy;
  }

  /** 返回估值模型版本。 */
  public String valuationPolicyVersion() {
    return valuationPolicyVersion;
  }

  /** 返回模型市值下限。 */
  public long minimumMarketCapCredits() {
    return minimumMarketCapCredits;
  }

  /** 返回模型市值上限。 */
  public long maximumMarketCapCredits() {
    return maximumMarketCapCredits;
  }

  /** 返回估值模型规范哈希。 */
  public String valuationPolicyHash() {
    return valuationPolicyHash;
  }

  /** 返回 Rust 计算的规范配置哈希。 */
  public String configurationHash() {
    return configurationHash;
  }

  /** 返回 Rust 编码且可再次交给 Rust 严格校验的版本化二进制快照。 */
  public byte[] canonicalSnapshot() {
    return canonicalSnapshot.clone();
  }

  /** 构造以指定主工具为入口的冻结市场范围配置。 */
  public MarketRuntimeConfigurationV1 marketRuntimeConfiguration(String primaryInstrumentId) {
    return new MarketRuntimeConfigurationV1(
        primaryInstrumentId, multiInstrumentEnabled, maximumInstrumentCount, true, false);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CampaignStartConfigurationV1)) {
      return false;
    }
    CampaignStartConfigurationV1 that = (CampaignStartConfigurationV1) other;
    return configurationHash.equals(that.configurationHash);
  }

  @Override
  public int hashCode() {
    return configurationHash.hashCode();
  }

  private static String requirePresent(String value, String field) {
    Objects.requireNonNull(value, field);
    if (value.trim().isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return value;
  }
}
