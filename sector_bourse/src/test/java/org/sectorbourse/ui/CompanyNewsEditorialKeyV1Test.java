/*
 * 测试职责：锁定 editorial.v1 新闻键的格式拒绝与军事行动模板家族分类。
 * 边界：只验证纯 Java 解析和分组，不读取游戏对象、存档或本地化资源。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CompanyNewsEditorialKeyV1Test {
  @Test
  void parsesStructuredActionAndResolvesFamily() {
    CompanyNewsEditorialKeyV1 key =
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_invasion_takeover.stage_1.pirates")
            .orElseThrow(() -> new AssertionError("expected editorial key to parse"));
    assertEquals("intel_invasion_takeover", key.eventType());
    assertEquals("stage_1", key.stage());
    assertEquals("pirates", key.factionId());
    assertEquals("takeover", key.templateFamily());
  }

  @Test
  void classifiesBlockadeRaidExpeditionAndPunitiveSeparately() {
    assertEquals(
        "blockade",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_invasion_blockade.active.faction")
            .orElseThrow(() -> new AssertionError("expected blockade key"))
            .templateFamily());
    assertEquals(
        "raid",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_invasion_raid.travel.faction")
            .orElseThrow(() -> new AssertionError("expected raid key"))
            .templateFamily());
    assertEquals(
        "expedition",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_invasion_expedition.stage_0.faction")
            .orElseThrow(() -> new AssertionError("expected expedition key"))
            .templateFamily());
    assertEquals(
        "punitive",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_invasion_punitive.stage_2.faction")
            .orElseThrow(() -> new AssertionError("expected punitive key"))
            .templateFamily());
  }

  @Test
  void classifiesPirateAndLuddicIntelAsHostilityEditorial() {
    assertEquals(
        "hostility",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_pirate_activity.tier_1.pirates")
            .orElseThrow(() -> new AssertionError("expected pirate key"))
            .templateFamily());
    assertEquals(
        "hostility",
        CompanyNewsEditorialKeyV1.parse("editorial.v1.intel_luddic_path_cells.sleeper.luddic_path")
            .orElseThrow(() -> new AssertionError("expected Luddic key"))
            .templateFamily());
  }

  @Test
  void rejectsLegacyHashesAndMalformedTokens() {
    assertFalse(
        CompanyNewsEditorialKeyV1.parse(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            .isPresent());
    assertFalse(
        CompanyNewsEditorialKeyV1.parse("editorial.v1.event.stage_bad token.faction").isPresent());
    assertFalse(CompanyNewsEditorialKeyV1.parse("editorial.v1.event.stage").isPresent());
    assertTrue(
        CompanyNewsEditorialKeyV1.parse("editorial.v1.player_market_transaction.signal.faction")
            .orElseThrow(() -> new AssertionError("expected player signal key"))
            .templateFamily()
            .isEmpty());
  }
}
