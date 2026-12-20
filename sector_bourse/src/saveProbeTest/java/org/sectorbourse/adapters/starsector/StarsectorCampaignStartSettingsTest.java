/*
 * 测试职责：验证开局冻结配置的规范 JSON 往返、摘要绑定和篡改拒绝。
 * 边界：纯 Java 单元测试，不读取 LunaLib、游戏 API 或持久化。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;

class StarsectorCampaignStartSettingsTest {
  @Test
  void frozenConfigurationRoundTripsThroughCanonicalJson() {
    EconomyCompanyProjectionPolicyV1 policy =
        new EconomyCompanyProjectionPolicyV1(
            "npc-equity-operating-company-v2",
            EnumSet.of(
                EconomySectorRoleV1.PRODUCTIVE,
                EconomySectorRoleV1.PROCESSING,
                EconomySectorRoleV1.SERVICES),
            EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
            true,
            false,
            false,
            false,
            repeat('1'));
    CampaignStartConfigurationV1 configuration =
        new CampaignStartConfigurationV1(
            1,
            100L,
            1_000_000L,
            Price.ofRaw(10_000L),
            true,
            16,
            policy,
            "valuation-v1",
            100L,
            1_000_000L,
            repeat('2'));

    String encoded = StarsectorCampaignStartSettings.encodeFrozen(configuration);
    CampaignStartConfigurationV1 decoded = StarsectorCampaignStartSettings.decodeFrozen(encoded);

    assertEquals(configuration, decoded);
    assertEquals(configuration.configurationHash(), decoded.configurationHash());
    assertEquals(
        "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325",
        configuration.configurationHash());
    assertEquals(1, decoded.ticksPerDay());
    assertEquals(100L, decoded.boardLotSize());
    assertEquals(1_000_000L, decoded.bootstrapSharesOutstandingUnits());
    assertTrue(
        encoded.contains("\"configurationHash\":\"" + configuration.configurationHash() + "\""));
  }

  @Test
  void frozenConfigurationRejectsTamperedHashAndUnknownField() {
    EconomyCompanyProjectionPolicyV1 policy =
        new EconomyCompanyProjectionPolicyV1(
            "npc-equity-operating-company-v2",
            EnumSet.of(EconomySectorRoleV1.PRODUCTIVE),
            EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
            repeat('1'));
    CampaignStartConfigurationV1 configuration =
        new CampaignStartConfigurationV1(
            1,
            1L,
            1_000_000L,
            Price.ofRaw(10_000L),
            true,
            4,
            policy,
            "valuation-v1",
            100L,
            1_000_000L,
            repeat('2'));
    String encoded = StarsectorCampaignStartSettings.encodeFrozen(configuration);
    String tampered = encoded.replace(configuration.configurationHash(), repeat('0'));
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorCampaignStartSettings.decodeFrozen(tampered));

    String unknown = encoded.substring(0, encoded.length() - 1) + ",\"unexpected\":true}";
    assertThrows(
        IllegalArgumentException.class,
        () -> StarsectorCampaignStartSettings.decodeFrozen(unknown));
  }

  private static String repeat(char value) {
    StringBuilder out = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      out.append(value);
    }
    return out.toString();
  }
}
