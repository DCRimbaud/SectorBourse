/*
 * 测试职责：锁定语义板块到五个公司目录类别的确定映射。
 * 失败不变量：未知板块必须稳定进入 frontier，不能抛错或复用其他类别。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CompanyCategoryResolverV1Test {
  @Test
  void mapsKnownSemanticSectors() {
    assertEquals(CompanyCategoryResolverV1.CIVIL, CompanyCategoryResolverV1.resolve("agriculture"));
    assertEquals(
        CompanyCategoryResolverV1.CIVIL, CompanyCategoryResolverV1.resolve("commercial_services"));
    assertEquals(CompanyCategoryResolverV1.CIVIL, CompanyCategoryResolverV1.resolve("logistics"));
    assertEquals(
        CompanyCategoryResolverV1.RESOURCES,
        CompanyCategoryResolverV1.resolve("energy_processing"));
    assertEquals(
        CompanyCategoryResolverV1.INDUSTRY, CompanyCategoryResolverV1.resolve("heavy_industry"));
    assertEquals(CompanyCategoryResolverV1.INDUSTRY, CompanyCategoryResolverV1.resolve("defense"));
    assertEquals(
        CompanyCategoryResolverV1.MEDICAL_RESEARCH,
        CompanyCategoryResolverV1.resolve("life_sciences"));
  }

  @Test
  void routesUnknownSectorToFrontier() {
    assertEquals(
        CompanyCategoryResolverV1.FRONTIER, CompanyCategoryResolverV1.resolve("mod_industry"));
  }

  @Test
  void rejectsEmptySector() {
    assertThrows(IllegalArgumentException.class, () -> CompanyCategoryResolverV1.resolve(" "));
  }
}
