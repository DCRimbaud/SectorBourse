/*
 * 测试职责：验证公司目录按稳定公司编号和势力商品类别唯一查询，并按语言返回默认名称。
 * 失败不变量：重复编号或重复势力类别键必须被拒绝，未知查询必须返回空。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class CompanyCatalogV1Test {
  @Test
  void indexesByCompanyIdAndFactionCategoryWithoutLocaleDependence() {
    CompanyCatalogV1 catalog =
        CompanyCatalogV1.of(
            Arrays.asList(entry("BlueSeaFisher", "civil", "蓝流渔业合作社", "Blue Current Fisheries")));

    assertEquals("蓝流渔业合作社", catalog.displayName("BlueSeaFisher", "civil", "zh-Hans", "fallback"));
    assertEquals(
        "Blue Current Fisheries",
        catalog.displayName("blueseafisher", "civil", "en-US", "fallback"));
    assertFalse(catalog.findByCompanyId("missing").isPresent());
  }

  @Test
  void rejectsDuplicateIdentityOrCategoryOwnership() {
    CompanyCatalogEntryV1 first =
        entry("BlueSeaFisher", "civil", "蓝流渔业合作社", "Blue Current Fisheries");
    CompanyCatalogEntryV1 duplicateId =
        entry(
            first.companyId(),
            "company.other.resources",
            "BlueSeaFisher",
            "resources",
            "潮脉资源集团",
            "Tideline Resources Group");
    CompanyCatalogEntryV1 duplicateCategory =
        entry(
            CompanyPortableIdV1.derive("BlueSeaFisher", "BlueSeaFisher", "civil", "other.civil"),
            "other.civil",
            "BlueSeaFisher",
            "civil",
            "另一家民生集团",
            "Another Provisions Group");

    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyCatalogV1.of(Arrays.asList(first, duplicateId)));
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyCatalogV1.of(Arrays.asList(first, duplicateCategory)));
  }

  @Test
  void emptyCatalogFallsBack() {
    assertEquals(
        "fallback",
        CompanyCatalogV1.empty().displayName("BlueSeaFisher", "civil", "zh-Hans", "fallback"));
  }

  @Test
  void rejectsChineseDisplayNamesLongerThanTenCodePoints() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            entry(
                "BlueSeaFisher",
                "industry",
                "辛达强权工业与国防集团",
                "Sindrian Diktat Industry and Defense Group"));
    assertEquals(
        "辛达工业国防",
        entry("BlueSeaFisher", "industry", "辛达工业国防", "Sindrian Diktat Industry and Defense Group")
            .chineseName());
  }

  private static CompanyCatalogEntryV1 entry(
      String factionId, String categoryId, String chineseName, String englishName) {
    String companyId =
        CompanyPortableIdV1.derive(
            "BlueSeaFisher", factionId, categoryId, "company." + factionId + "." + categoryId);
    return entry(
        companyId,
        "company." + factionId + "." + categoryId,
        factionId,
        categoryId,
        chineseName,
        englishName);
  }

  private static CompanyCatalogEntryV1 entry(
      String companyId,
      String profileId,
      String factionId,
      String categoryId,
      String chineseName,
      String englishName) {
    return new CompanyCatalogEntryV1(
        companyId,
        profileId,
        "BlueSeaFisher",
        factionId,
        categoryId,
        chineseName,
        englishName,
        "BCF",
        "MANUAL",
        "PUBLIC");
  }

  @Test
  void acceptsCanonicalEntryList() {
    CompanyCatalogEntryV1 entry =
        entry("BlueSeaFisher", "civil", "蓝流渔业合作社", "Blue Current Fisheries");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));

    assertEquals(1, catalog.entries().size());
  }

  @Test
  void displayNameOverrideChangesOnlyPresentationText() {
    CompanyCatalogEntryV1 base =
        entry("BlueSeaFisher", "civil", "蓝流渔业合作社", "Blue Current Fisheries");
    CompanyCatalogEntryV1 renamed = base.withDisplayNameOverride("玩家自选集团");

    assertEquals(base.companyId(), renamed.companyId());
    assertEquals("玩家自选集团", renamed.displayName("zh-Hans"));
    assertEquals("玩家自选集团", renamed.displayName("en-US"));
    assertEquals("蓝流渔业合作社", base.displayName("zh-Hans"));
    assertEquals(base.chineseName(), renamed.withDisplayNameOverride(" ").chineseName());
  }
}
