/*
 * 测试职责：校验运行时公司目录 CSV 的行数、唯一键、固定分类集合和可移植编号。
 * 失败不变量：任何目录编号重算不一致、重复势力类别或缺失类别都必须失败。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;

class CompanyCatalogResourceContractTest {
  private static final Path CATALOG =
      Paths.get("mod/sector_bourse/data/config/sector_bourse/company_catalog.csv");

  @Test
  void everyRuntimeRowHasThePortableIdAndUniqueCategoryOwnership() throws IOException {
    List<String> lines = Files.readAllLines(CATALOG, StandardCharsets.UTF_8);
    assertEquals(
        "\"CompanyId\",\"ProfileId\",\"SourceModId\",\"FactionId\",\"CategoryId\","
            + "\"ChineseName\",\"EnglishName\",\"Ticker\",\"CatalogSource\",\"RuntimeState\"",
        lines.get(0));

    List<CompanyCatalogEntryV1> entries =
        lines.subList(1, lines.size()).stream()
            .filter(line -> !line.trim().isEmpty())
            .map(CompanyCatalogResourceContractTest::entry)
            .collect(java.util.stream.Collectors.toList());
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(entries);
    Set<String> factions = new HashSet<String>();
    for (CompanyCatalogEntryV1 entry : entries) {
      factions.add(entry.factionId());
      assertEquals(
          entry.companyId(),
          CompanyPortableIdV1.derive(
              entry.sourceModId(), entry.factionId(), entry.categoryId(), entry.profileId()));
    }

    assertEquals(245, catalog.entries().size());
    assertEquals(49, factions.size());
    assertEquals(5, entries.size() / factions.size());
    assertEquals(
        "澄明民生供给",
        catalog
            .findByFactionCategory("player", "civil")
            .orElseThrow(AssertionError::new)
            .chineseName());
    assertEquals(
        "Acumen Life Sciences",
        catalog
            .findByFactionCategory("player", "medical_research")
            .orElseThrow(AssertionError::new)
            .englishName());
    Map<String, String> expectedCuratedNames = new HashMap<String, String>();
    expectedCuratedNames.put("company.sindrian_diktat.industry_candidate", "辛达德拉孔国防");
    expectedCuratedNames.put("company.sindrian_diktat.frontier_candidate", "辛达普拉克斯新业");
    expectedCuratedNames.put("company.luddic_church.medical_research_candidate", "卢德慈誓医疗");
    expectedCuratedNames.put("company.cfu.medical_research_candidate", "天工螺旋生医");
    expectedCuratedNames.put("company.hsi.frontier_candidate", "光环蜃景新业");
    expectedCuratedNames.put("company.red_stripe.medical_research_candidate", "红条圣约军医");
    expectedCuratedNames.put("company.mayasura.industry_candidate", "玛雅苏兰海军船坞");
    Set<String> chineseNames = new HashSet<String>();
    Set<String> englishNames = new HashSet<String>();
    Set<String> tickers = new HashSet<String>();
    for (CompanyCatalogEntryV1 entry : entries) {
      assertTrue(
          chineseNames.add(entry.chineseName()), "duplicate ChineseName: " + entry.profileId());
      assertTrue(
          englishNames.add(entry.englishName()), "duplicate EnglishName: " + entry.profileId());
      assertTrue(
          entry.chineseName().codePointCount(0, entry.chineseName().length()) <= 10,
          "ChineseName exceeds 10 code points: " + entry.profileId());
      if ("sector_bourse".equals(entry.sourceModId()) && "player".equals(entry.factionId())) {
        int chineseNameCodePoints =
            entry.chineseName().codePointCount(0, entry.chineseName().length());
        assertTrue(
            chineseNameCodePoints >= 5 && chineseNameCodePoints <= 6,
            "player company default name must contain 5 to 6 Chinese characters: "
                + entry.profileId());
      }
      assertTrue(
          entry.englishName().codePointCount(0, entry.englishName().length()) <= 64,
          "EnglishName exceeds 64 code points: " + entry.profileId());
      if (expectedCuratedNames.containsKey(entry.profileId())) {
        assertEquals(
            expectedCuratedNames.get(entry.profileId()),
            entry.chineseName(),
            "curated faction brand mismatch: " + entry.profileId());
      }
      assertTrue(entry.ticker().matches("[A-Z]{3}"), "invalid Ticker: " + entry.ticker());
      assertTrue(tickers.add(entry.ticker()), "duplicate Ticker: " + entry.ticker());
      CompanyIdentityV1 legacy =
          new CompanyIdentityV1(
              CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
              entry.factionId(),
              representativeSector(entry.categoryId()),
              Optional.<String>empty(),
              0L,
              "sxb.company.equity.catalog-fixture");
      CompanyCatalogAliasV1 alias =
          CompanyCatalogAliasV1.resolve(legacy, catalog)
              .orElseThrow(() -> new AssertionError("missing alias: " + entry.profileId()));
      assertEquals(entry.companyId(), alias.portableCompanyId());
    }
    assertTrue(
        new HashSet<String>(
                Arrays.asList("civil", "resources", "industry", "medical_research", "frontier"))
            .containsAll(
                entries.stream()
                    .map(CompanyCatalogEntryV1::categoryId)
                    .collect(java.util.stream.Collectors.toSet())));
  }

  private static String representativeSector(String categoryId) {
    if ("civil".equals(categoryId)) {
      return "population";
    }
    if ("resources".equals(categoryId)) {
      return "mining";
    }
    if ("industry".equals(categoryId)) {
      return "heavy_industry";
    }
    if ("medical_research".equals(categoryId)) {
      return "life_sciences";
    }
    return "catalog_frontier_probe";
  }

  private static CompanyCatalogEntryV1 entry(String line) {
    String[] fields = line.substring(1, line.length() - 1).split("\",\"", -1);
    assertEquals(10, fields.length, "Unexpected company catalog CSV column count");
    return new CompanyCatalogEntryV1(
        fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6], fields[7],
        fields[8], fields[9]);
  }
}
