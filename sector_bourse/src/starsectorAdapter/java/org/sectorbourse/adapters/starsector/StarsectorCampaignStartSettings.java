/*
 * 职责：把当前设置解析为一份不可变开局配置，并按存档冻结值校验估值策略版本与哈希。
 * 边界：只读取显式开局字段，不读取显示、最大杠杆、订单容量等中途可改设置。
 * 失败语义：估值模型版本或哈希不匹配时拒绝恢复；旧档推断只覆盖快照可证明的节奏与每手股数。
 */
package org.sectorbourse.adapters.starsector;

import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper.DecodedStoredRuntimeParts;
import org.sectorbourse.adapters.starsector.market.StarsectorNpcEquityBootstrapValuationPortV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;

/** Starsector 设置到存档冻结开局配置的窄适配器。 */
public final class StarsectorCampaignStartSettings {
  private StarsectorCampaignStartSettings() {}

  /** 从当前设置生成仅用于新战役及其首次保存的开局配置。 */
  public static CampaignStartConfigurationV1 loadCurrent() {
    StarsectorMarketRuntimeSettings.InstrumentScopeV1 marketScope =
        StarsectorMarketRuntimeSettings.loadInstrumentScope();
    EconomyCompanyProjectionPolicyV1 companyPolicy =
        StarsectorCompanySettings.loadProjectionPolicy();
    NpcEquityBootstrapValuationPortV1 valuationPort =
        StarsectorCompanySettings.loadBootstrapValuationPolicy();
    NpcEquityBootstrapValuationPortV1.PolicyV1 valuationPolicy = valuationPort.policy();
    Price fallbackPrice = StarsectorCompanySettings.loadBootstrapFallbackPrice();
    return new CampaignStartConfigurationV1(
        StarsectorMarketRuntimeSettings.loadTicksPerDay(),
        StarsectorMarketRuntimeSettings.loadBoardLotSize(),
        StarsectorCompanySettings.loadBootstrapSharesOutstanding(),
        fallbackPrice,
        marketScope.multiInstrumentEnabled(),
        marketScope.maximumInstrumentCount(),
        companyPolicy,
        valuationPolicy.policyVersion(),
        valuationPolicy.minimumMarketCapCredits(),
        valuationPolicy.maximumMarketCapCredits(),
        valuationPolicy.policyHash());
  }

  /** 从旧 v1-v4 journal 的六域快照推断过渡配置；节奏与每手股数取自快照而非当前设置。 */
  public static CampaignStartConfigurationV1 inferLegacy(
      Map<GenerationDomain, String> selectedParts) {
    return inferLegacy(selectedParts, loadCurrent());
  }

  /** 使用显式当前配置推断旧 journal 的节奏和每手股数，供纯离线夹具复用。 */
  static CampaignStartConfigurationV1 inferLegacy(
      Map<GenerationDomain, String> selectedParts, CampaignStartConfigurationV1 baseConfiguration) {
    Objects.requireNonNull(selectedParts, "selectedParts");
    Objects.requireNonNull(baseConfiguration, "baseConfiguration");
    DecodedStoredRuntimeParts stored =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(selectedParts);
    RuntimeFillSealedSnapshotV1 primary = stored.snapshot().fillPortfolio().primary();
    if (primary == null) {
      throw new IllegalArgumentException("legacy journal has no primary market lane");
    }
    FillStagedCommitMarketStateV1 currentMarket = primary.currentMarketState();
    return baseConfiguration.withLegacyCadenceAndLot(
        Math.toIntExact(currentMarket.dayState().ticksPerDay()),
        currentMarket.snapshot().lotSizeUnits().units());
  }

  /**
   * 按存档中的模型版本和参数重建估值策略，并校验规范哈希。
   *
   * @param configuration 存档开局配置
   * @return 已验证估值策略
   * @throws IllegalArgumentException 模型版本不支持或哈希不匹配时抛出
   */
  public static NpcEquityBootstrapValuationPortV1 resolveValuationPolicy(
      CampaignStartConfigurationV1 configuration) {
    Objects.requireNonNull(configuration, "configuration");
    NpcEquityBootstrapValuationPortV1 policy =
        new StarsectorNpcEquityBootstrapValuationPortV1(
            configuration.minimumMarketCapCredits(), configuration.maximumMarketCapCredits());
    if (!policy.policy().policyVersion().equals(configuration.valuationPolicyVersion())) {
      throw new IllegalArgumentException(
          "unsupported valuation policy version: " + configuration.valuationPolicyVersion());
    }
    if (!policy.policy().policyHash().equals(configuration.valuationPolicyHash())) {
      throw new IllegalArgumentException("frozen valuation policy hash mismatch");
    }
    return policy;
  }
}
