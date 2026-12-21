/*
 * 测试职责：锁定开局配置的字段范围、规范哈希和旧档节奏/每手股数保留语义。
 * 边界：不读取游戏设置或存档，只验证不可变合同。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** 开局冻结配置的纯域合同回归。 */
class CampaignStartConfigurationV1Test {
  @Test
  void allFrozenFieldsParticipateInStableConfigurationHash() {
    CampaignStartConfigurationV1 defaults = defaults();
    CampaignStartConfigurationV1 twoTicks =
        new CampaignStartConfigurationV1(
            2,
            defaults.boardLotSize(),
            defaults.bootstrapSharesOutstandingUnits(),
            defaults.bootstrapFallbackPrice(),
            defaults.multiInstrumentEnabled(),
            defaults.maximumInstrumentCount(),
            defaults.companyProjectionPolicy(),
            defaults.valuationPolicyVersion(),
            defaults.minimumMarketCapCredits(),
            defaults.maximumMarketCapCredits(),
            defaults.valuationPolicyHash());
    CampaignStartConfigurationV1 lot200 =
        new CampaignStartConfigurationV1(
            defaults.ticksPerDay(),
            200L,
            defaults.bootstrapSharesOutstandingUnits(),
            defaults.bootstrapFallbackPrice(),
            defaults.multiInstrumentEnabled(),
            defaults.maximumInstrumentCount(),
            defaults.companyProjectionPolicy(),
            defaults.valuationPolicyVersion(),
            defaults.minimumMarketCapCredits(),
            defaults.maximumMarketCapCredits(),
            defaults.valuationPolicyHash());

    assertEquals(64, defaults.configurationHash().length());
    assertEquals(defaults, defaults());
    assertNotEquals(defaults.configurationHash(), twoTicks.configurationHash());
    assertNotEquals(defaults.configurationHash(), lot200.configurationHash());
  }

  @Test
  void legacyTransitionReplacesOnlyProvableCadenceAndLot() {
    CampaignStartConfigurationV1 defaults = defaults();
    CampaignStartConfigurationV1 legacy = defaults.withLegacyCadenceAndLot(3, 25L);

    assertEquals(3, legacy.ticksPerDay());
    assertEquals(25L, legacy.boardLotSize());
    assertEquals(
        defaults.bootstrapSharesOutstandingUnits(), legacy.bootstrapSharesOutstandingUnits());
    assertEquals(defaults.bootstrapFallbackPrice(), legacy.bootstrapFallbackPrice());
    assertEquals(defaults.companyProjectionPolicy(), legacy.companyProjectionPolicy());
    assertEquals(defaults.valuationPolicyHash(), legacy.valuationPolicyHash());
    assertNotEquals(defaults.configurationHash(), legacy.configurationHash());
  }

  @Test
  void invalidBoundsAndValuationHashFailClosed() {
    CampaignStartConfigurationV1 defaults = defaults();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CampaignStartConfigurationV1(
                0,
                defaults.boardLotSize(),
                defaults.bootstrapSharesOutstandingUnits(),
                defaults.bootstrapFallbackPrice(),
                defaults.multiInstrumentEnabled(),
                defaults.maximumInstrumentCount(),
                defaults.companyProjectionPolicy(),
                defaults.valuationPolicyVersion(),
                defaults.minimumMarketCapCredits(),
                defaults.maximumMarketCapCredits(),
                defaults.valuationPolicyHash()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CampaignStartConfigurationV1(
                defaults.ticksPerDay(),
                0L,
                defaults.bootstrapSharesOutstandingUnits(),
                defaults.bootstrapFallbackPrice(),
                defaults.multiInstrumentEnabled(),
                defaults.maximumInstrumentCount(),
                defaults.companyProjectionPolicy(),
                defaults.valuationPolicyVersion(),
                defaults.minimumMarketCapCredits(),
                defaults.maximumMarketCapCredits(),
                defaults.valuationPolicyHash()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CampaignStartConfigurationV1(
                defaults.ticksPerDay(),
                defaults.boardLotSize(),
                defaults.bootstrapSharesOutstandingUnits(),
                defaults.bootstrapFallbackPrice(),
                defaults.multiInstrumentEnabled(),
                defaults.maximumInstrumentCount(),
                defaults.companyProjectionPolicy(),
                defaults.valuationPolicyVersion(),
                defaults.minimumMarketCapCredits(),
                defaults.maximumMarketCapCredits(),
                "invalid"));
  }

  private static CampaignStartConfigurationV1 defaults() {
    NpcEquityBootstrapValuationPolicyV1 valuation =
        new NpcEquityBootstrapValuationPolicyV1(
            "npc-equity-market-cap-anchor-v4",
            6_300_000_000L,
            20_000_000_000L,
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1");
    return new CampaignStartConfigurationV1(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(1_000_000L),
        true,
        100,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        valuation.policyVersion(),
        valuation.minimumMarketCapCredits(),
        valuation.maximumMarketCapCredits(),
        valuation.policyHash());
  }
}
