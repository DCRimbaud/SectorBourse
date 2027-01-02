/*
 * 测试职责：递归校验原版公司目录与 company_catalog.d 分片的行数、归属、唯一键、命名、Ticker 和可移植编号。
 * 失败不变量：任何目录编号重算不一致、来源归属漂移、重复公司或缺失类别都必须失败。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;

class CompanyCatalogResourceContractTest {
  private static final Path CATALOG_ROOT = Paths.get("mod/sector_bourse/data/config/sector_bourse");
  private static final Path CATALOG = CATALOG_ROOT.resolve("company_catalog.csv");
  private static final Path CATALOG_DIRECTORY = CATALOG_ROOT.resolve("company_catalog.d");
  private static final String HEADER =
      "\"CompanyId\",\"ProfileId\",\"SourceModId\",\"FactionId\",\"CategoryId\","
          + "\"ChineseName\",\"EnglishName\",\"Ticker\",\"CatalogSource\",\"RuntimeState\"";

  @Test
  void everyRuntimeRowHasThePortableIdAndUniqueCategoryOwnership() throws IOException {
    List<CompanyCatalogEntryV1> vanilla = readCatalogFile(CATALOG);
    assertEquals(54, vanilla.size());
    assertEquals(6, factions(vanilla).size());
    for (CompanyCatalogEntryV1 entry : vanilla) {
      assertEquals("vanilla", entry.sourceModId(), "base catalog must contain only vanilla");
    }
    assertCuratedSectorCoverage(vanilla);

    List<Path> fragmentFiles = catalogFiles();
    assertEquals(54, fragmentFiles.size());
    Map<String, List<CompanyCatalogEntryV1>> bySource =
        new LinkedHashMap<String, List<CompanyCatalogEntryV1>>();
    bySource.put("vanilla", vanilla);
    for (Path path : fragmentFiles) {
      String token =
          java.util.Objects.requireNonNull(path.getFileName(), "catalog file name")
              .toString()
              .replaceFirst("\\.csv$", "");
      assertTrue(isSafeToken(token), "unsafe catalog file token: " + token);
      List<CompanyCatalogEntryV1> entries = readCatalogFile(path);
      assertFalse(entries.isEmpty(), "empty catalog fragment: " + path);
      for (CompanyCatalogEntryV1 entry : entries) {
        assertEquals(token, entry.sourceModId(), "file name must equal exact Mod ID: " + path);
      }
      assertFalse(bySource.containsKey(token), "duplicate source catalog: " + token);
      bySource.put(token, entries);
    }
    assertEquals(55, bySource.size());

    List<CompanyCatalogEntryV1> entries = new ArrayList<CompanyCatalogEntryV1>();
    for (List<CompanyCatalogEntryV1> sourceEntries : bySource.values()) {
      entries.addAll(sourceEntries);
    }
    assertEquals(612, entries.size());
    assertEquals(68, factions(entries).size());
    assertEquals(9, entries.size() / factions(entries).size());
    assertCuratedSectorCoverage(entries);

    Set<String> companyIds = new HashSet<String>();
    Set<String> profileIds = new HashSet<String>();
    Set<String> chineseNames = new HashSet<String>();
    Set<String> englishNames = new HashSet<String>();
    Set<String> tickers = new HashSet<String>();
    Map<String, String> expectedCuratedNames = curatedNames();
    for (CompanyCatalogEntryV1 entry : entries) {
      assertTrue(companyIds.add(entry.companyId()), "duplicate CompanyId: " + entry.companyId());
      assertTrue(profileIds.add(entry.profileId()), "duplicate ProfileId: " + entry.profileId());
      assertTrue(
          chineseNames.add(entry.chineseName()), "duplicate ChineseName: " + entry.profileId());
      assertTrue(
          englishNames.add(entry.englishName()), "duplicate EnglishName: " + entry.profileId());
      assertTrue(
          entry.chineseName().codePointCount(0, entry.chineseName().length()) <= 10,
          "ChineseName exceeds 10 code points: " + entry.profileId());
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
      assertEquals(
          portableCompanyId(entry),
          entry.companyId(),
          "portable company id drifted: " + entry.profileId());
    }
    assertEquals(
        new HashSet<String>(
            Arrays.asList("civil", "resources", "industry", "medical_research")),
        categories(entries));
    CompanyCatalogEntryV1 testament =
        find(entries, "company.sector.red_stripe.heavy_industry");
    assertEquals("Red_stripe", testament.sourceModId());
    assertEquals("red_stripe", testament.factionId());
    assertEquals("圣约工业集团", testament.chineseName());
    assertEquals("Testament Industrial Group", testament.englishName());
    assertEquals("TIG", testament.ticker());
    CompanyCatalogEntryV1 vower =
        find(entries, "company.sector.red_stripe_vower.heavy_industry");
    assertEquals("Red_stripe", vower.sourceModId());
    assertEquals("red_stripe_vower", vower.factionId());
    assertEquals("折桅船舶", vower.chineseName());
    assertEquals("Brokenmast Shipbuilding", vower.englishName());
  }

  private static List<Path> catalogFiles() throws IOException {
    List<Path> files = new ArrayList<Path>();
    if (!Files.isDirectory(CATALOG_DIRECTORY)) {
      return files;
    }
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(CATALOG_DIRECTORY, "*.csv")) {
      for (Path path : stream) {
        files.add(path);
      }
    }
    files.sort(Path::compareTo);
    return files;
  }

  private static List<CompanyCatalogEntryV1> readCatalogFile(Path path) throws IOException {
    List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
    assertEquals(HEADER, lines.get(0), "catalog header mismatch: " + path);
    List<CompanyCatalogEntryV1> entries = new ArrayList<CompanyCatalogEntryV1>();
    for (int index = 1; index < lines.size(); index++) {
      String line = lines.get(index);
      if (!line.trim().isEmpty()) {
        entries.add(entry(line));
      }
    }
    return entries;
  }

  private static Set<String> factions(List<CompanyCatalogEntryV1> entries) {
    Set<String> factions = new HashSet<String>();
    for (CompanyCatalogEntryV1 entry : entries) {
      factions.add(entry.factionId());
    }
    return factions;
  }

  private static Set<String> categories(List<CompanyCatalogEntryV1> entries) {
    Set<String> categories = new HashSet<String>();
    for (CompanyCatalogEntryV1 entry : entries) {
      categories.add(entry.categoryId());
    }
    return categories;
  }

  private static void assertCuratedSectorCoverage(List<CompanyCatalogEntryV1> entries) {
    Set<String> expectedSectors =
        new HashSet<String>(
            Arrays.asList(
                "food_production",
                "mining",
                "refining",
                "energy_processing",
                "heavy_industry",
                "consumer_goods",
                "fleet_services",
                "medical_sciences",
                "advanced_materials"));
    Map<String, List<CompanyCatalogEntryV1>> byFaction =
        new LinkedHashMap<String, List<CompanyCatalogEntryV1>>();
    for (CompanyCatalogEntryV1 entry : entries) {
      String key = entry.sourceModId() + "|" + entry.factionId();
      byFaction.computeIfAbsent(key, ignored -> new ArrayList<CompanyCatalogEntryV1>()).add(entry);
    }
    for (Map.Entry<String, List<CompanyCatalogEntryV1>> entry : byFaction.entrySet()) {
      assertEquals(9, entry.getValue().size(), "faction entry count: " + entry.getKey());
      Set<String> sectorIds = new HashSet<String>();
      for (CompanyCatalogEntryV1 item : entry.getValue()) {
        assertTrue(
            item.profileId().startsWith("company.sector."),
            "must not retain legacy wide-category company: " + item.profileId());
        String suffix = item.profileId().substring(item.profileId().lastIndexOf('.') + 1);
        assertTrue(sectorIds.add(suffix), "duplicate sector profile: " + item.profileId());
      }
      assertEquals(expectedSectors, sectorIds, "semantic sectors: " + entry.getKey());
    }
  }

  private static Map<String, String> curatedNames() {
    Map<String, String> names = new HashMap<String, String>();
    names.put("company.sector.red_stripe.heavy_industry", "圣约工业集团");
    names.put("company.sector.red_stripe.food_production", "穗信食品工业");
    names.put("company.sector.red_stripe_vower.heavy_industry", "折桅船舶");
    names.put("company.sector.red_stripe_vower.food_production", "归曙农产");
    names.put("company.sector.cfu.heavy_industry", "天工造船集团");
    names.put("company.sector.cfu.medical_sciences", "织命生物医药");
    names.put("company.sector.player.heavy_industry", "构境精密工业");
    names.put("company.sector.player.medical_sciences", "知微生物医药");
    names.put("company.sector.sindrian_diktat.energy_processing", "烈令能源");
    names.put("company.sector.luddic_church.medical_sciences", "慈爱生物医药");
    names.put("company.sector.mayasura.heavy_industry", "加鲁达船舶重工");
    names.put("company.sector.knights_of_selkie.energy_processing", "明烛能源科技");
    return names;
  }

  private static CompanyCatalogEntryV1 find(List<CompanyCatalogEntryV1> entries, String profileId) {
    for (CompanyCatalogEntryV1 entry : entries) {
      if (profileId.equals(entry.profileId())) {
        return entry;
      }
    }
    throw new AssertionError("catalog entry missing: " + profileId);
  }

  private static boolean isSafeToken(String value) {
    if (value == null
        || value.isEmpty()
        || !value.equals(value.trim())
        || ".".equals(value)
        || "..".equals(value)
        || value.contains("..")
        || value.indexOf('/') >= 0
        || value.indexOf('\\') >= 0) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (Character.isISOControl(character) || "<>:\"|?*".indexOf(character) >= 0) {
        return false;
      }
      if (!((character >= 'a' && character <= 'z')
          || (character >= 'A' && character <= 'Z')
          || (character >= '0' && character <= '9')
          || character == ' '
          || character == '.'
          || character == '_'
          || character == '-')) {
        return false;
      }
    }
    return true;
  }

  private static String portableCompanyId(CompanyCatalogEntryV1 entry) {
    try {
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      writeText(output, "sxb.company.identity.v1");
      writeText(output, entry.sourceModId());
      writeText(output, entry.factionId());
      writeText(output, entry.categoryId());
      writeText(output, entry.profileId());
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(output.toByteArray());
      return "company.v1." + hexadecimal(digest);
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static void writeText(ByteArrayOutputStream output, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    output.write((bytes.length >>> 24) & 0xff);
    output.write((bytes.length >>> 16) & 0xff);
    output.write((bytes.length >>> 8) & 0xff);
    output.write(bytes.length & 0xff);
    output.write(bytes, 0, bytes.length);
  }

  private static String hexadecimal(byte[] bytes) {
    char[] result = new char[bytes.length * 2];
    char[] digits = "0123456789abcdef".toCharArray();
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      result[index * 2] = digits[value >>> 4];
      result[index * 2 + 1] = digits[value & 0x0f];
    }
    return new String(result);
  }

  private static CompanyCatalogEntryV1 entry(String line) {
    String[] fields = line.substring(1, line.length() - 1).split("\",\"", -1);
    assertEquals(10, fields.length, "Unexpected company catalog CSV column count");
    return new CompanyCatalogEntryV1(
        fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6], fields[7],
        fields[8], fields[9]);
  }
}
