/*
 * 职责：冻结每份战役首次保存时确定的市场节奏、交易单位、公司纳入和估值政策参数。
 * 边界：不包含显示偏好、最大杠杆或订单容量等中途可改设置，也不读取游戏或持久化适配器。
 * 失败语义：版本、范围、枚举集合或策略哈希非法时拒绝构造，避免旧档被当前配置静默重解释。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** 随存档冻结的开局配置及其规范摘要。 */
public final class CampaignStartConfigurationV1 {
  /** 当前开局配置 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 以游戏日计的同步市场 tick 上限。 */
  public static final int MAXIMUM_TICKS_PER_DAY = 4_096;

  /** 单只股票每手股数上限。 */
  public static final long MAXIMUM_BOARD_LOT_SIZE = 1_000_000L;

  /** bootstrap 股本单位上限。 */
  public static final long MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING = 1_000_000_000_000L;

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

  /**
   * 创建一份经过范围和政策校验的开局配置。
   *
   * @param ticksPerDay 每游戏日同步 tick 数
   * @param boardLotSize 每手股数
   * @param bootstrapSharesOutstandingUnits bootstrap 股本单位
   * @param bootstrapFallbackPrice 无 mark 时的回退价
   * @param multiInstrumentEnabled 是否启用多市场通道
   * @param maximumInstrumentCount 开局市场范围上限
   * @param companyProjectionPolicy 公司纳入与资格策略
   * @param valuationPolicyVersion 估值模型版本
   * @param minimumMarketCapCredits 模型市值下限
   * @param maximumMarketCapCredits 模型市值上限
   * @param valuationPolicyHash 估值模型规范哈希
   */
  public CampaignStartConfigurationV1(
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
      String valuationPolicyHash) {
    if (ticksPerDay < 1 || ticksPerDay > MAXIMUM_TICKS_PER_DAY) {
      throw new IllegalArgumentException("ticksPerDay is outside the supported range");
    }
    if (boardLotSize < 1L || boardLotSize > MAXIMUM_BOARD_LOT_SIZE) {
      throw new IllegalArgumentException("boardLotSize is outside the supported range");
    }
    if (bootstrapSharesOutstandingUnits < 1L
        || bootstrapSharesOutstandingUnits > MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING) {
      throw new IllegalArgumentException(
          "bootstrapSharesOutstandingUnits is outside the supported range");
    }
    if (maximumInstrumentCount < 1
        || maximumInstrumentCount > MarketRuntimeConfigurationV1.MAX_SUPPORTED_INSTRUMENTS) {
      throw new IllegalArgumentException("maximumInstrumentCount is outside the supported range");
    }
    if (minimumMarketCapCredits <= 0L || maximumMarketCapCredits < minimumMarketCapCredits) {
      throw new IllegalArgumentException("market-cap bounds must be positive and ordered");
    }
    this.ticksPerDay = ticksPerDay;
    this.boardLotSize = boardLotSize;
    this.bootstrapSharesOutstandingUnits = bootstrapSharesOutstandingUnits;
    this.bootstrapFallbackPrice =
        Objects.requireNonNull(bootstrapFallbackPrice, "bootstrapFallbackPrice");
    this.multiInstrumentEnabled = multiInstrumentEnabled;
    this.maximumInstrumentCount = maximumInstrumentCount;
    this.companyProjectionPolicy =
        Objects.requireNonNull(companyProjectionPolicy, "companyProjectionPolicy");
    this.valuationPolicyVersion =
        requireIdentifier(valuationPolicyVersion, "valuationPolicyVersion");
    this.minimumMarketCapCredits = minimumMarketCapCredits;
    this.maximumMarketCapCredits = maximumMarketCapCredits;
    this.valuationPolicyHash = requireHash(valuationPolicyHash, "valuationPolicyHash");
    this.configurationHash = computeHash();
  }

  /**
   * 保留全部政策，只替换旧档快照可证明的市场节奏和每手股数。
   *
   * @param legacyTicksPerDay 旧档当前日状态中的每游戏日 tick
   * @param legacyBoardLotSize 旧档当前工具规格中的每手股数
   * @return 新的过渡配置
   */
  public CampaignStartConfigurationV1 withLegacyCadenceAndLot(
      int legacyTicksPerDay, long legacyBoardLotSize) {
    return new CampaignStartConfigurationV1(
        legacyTicksPerDay,
        legacyBoardLotSize,
        bootstrapSharesOutstandingUnits,
        bootstrapFallbackPrice,
        multiInstrumentEnabled,
        maximumInstrumentCount,
        companyProjectionPolicy,
        valuationPolicyVersion,
        minimumMarketCapCredits,
        maximumMarketCapCredits,
        valuationPolicyHash);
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

  /** 返回把全部冻结字段纳入摘要的规范哈希。 */
  public String configurationHash() {
    return configurationHash;
  }

  /** 构造以指定主工具为入口的冻结市场范围配置。 */
  public MarketRuntimeConfigurationV1 marketRuntimeConfiguration(String primaryInstrumentId) {
    return new MarketRuntimeConfigurationV1(
        primaryInstrumentId, multiInstrumentEnabled, maximumInstrumentCount, true, false);
  }

  private String computeHash() {
    java.util.List<String> fields = new java.util.ArrayList<String>();
    fields.add(Integer.toString(SCHEMA_VERSION));
    fields.add(Integer.toString(ticksPerDay));
    fields.add(Long.toString(boardLotSize));
    fields.add(Long.toString(bootstrapSharesOutstandingUnits));
    fields.add(Long.toString(bootstrapFallbackPrice.raw()));
    fields.add(Boolean.toString(multiInstrumentEnabled));
    fields.add(Integer.toString(maximumInstrumentCount));
    fields.add(companyProjectionPolicy.policyVersion());
    for (org.sectorbourse.contracts.economy.EconomySectorRoleV1 role :
        companyProjectionPolicy.eligibleRoles()) {
      fields.add(role.name());
    }
    fields.add("|");
    for (org.sectorbourse.contracts.economy.EconomyIndustryKindV1 kind :
        companyProjectionPolicy.eligibleKinds()) {
      fields.add(kind.name());
    }
    fields.add(Boolean.toString(companyProjectionPolicy.allowPlayerOwned()));
    fields.add(Boolean.toString(companyProjectionPolicy.allowNonFunctional()));
    fields.add(Boolean.toString(companyProjectionPolicy.allowBuilding()));
    fields.add(Boolean.toString(companyProjectionPolicy.allowUpgrading()));
    fields.add(companyProjectionPolicy.policyHash());
    fields.add(valuationPolicyVersion);
    fields.add(Long.toString(minimumMarketCapCredits));
    fields.add(Long.toString(maximumMarketCapCredits));
    fields.add(valuationPolicyHash);
    return RuntimeSnapshotDigest.sha256(
        "SECTOR_BOURSE_CAMPAIGN_START_CONFIGURATION_V1", fields.toArray(new String[fields.size()]));
  }

  private static String requireIdentifier(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()
        || value.length() > 96
        || !value.chars().allMatch(character -> character >= 0x21 && character <= 0x7e)) {
      throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
    }
    return value;
  }

  private static String requireHash(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64
        || !value
            .chars()
            .allMatch(
                character ->
                    character >= '0' && character <= '9' || character >= 'a' && character <= 'f')) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 digest");
    }
    return value;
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
}
