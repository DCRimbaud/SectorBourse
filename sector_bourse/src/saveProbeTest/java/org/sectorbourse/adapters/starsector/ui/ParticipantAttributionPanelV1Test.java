/*
 * 测试职责：验证参与者归因页面能把原始游戏市场 ID 与稳定公开信号市场键匹配起来。
 * 边界：纯字符串身份比较，不加载游戏、原生库或正式存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ParticipantAttributionPanelV1Test {
  private static final String RAW_MARKET = "market_星系 2182_moon_system_2182_system_2182:planet_0_0";
  private static final String CANONICAL_MARKET =
      "sxbx1-5ac77bb3b3a8d77e1eb23d1e9486c977f300defc9fe55e5d0b611630ef5792e4";

  @Test
  void matchesRawModMarketIdWithCanonicalSignalMarketId() {
    assertTrue(ParticipantAttributionPanelV1.marketIdentityMatches(RAW_MARKET, CANONICAL_MARKET));
    assertTrue(
        ParticipantAttributionPanelV1.marketIdentityMatches(CANONICAL_MARKET, CANONICAL_MARKET));
    assertTrue(
        ParticipantAttributionPanelV1.marketIdentityMatches(
            "Market_System_29eb:Planet_4", "market_system_29eb:planet_4"));
    assertFalse(
        ParticipantAttributionPanelV1.marketIdentityMatches(
            RAW_MARKET, "market_system_29eb:planet_4"));
    assertFalse(ParticipantAttributionPanelV1.marketIdentityMatches(null, CANONICAL_MARKET));
  }
}
