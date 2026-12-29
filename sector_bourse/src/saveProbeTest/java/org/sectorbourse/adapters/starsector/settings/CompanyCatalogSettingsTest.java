/*
 * 测试职责：验证公司目录按启用 Mod 合并、规范化唯一匹配、外部优先与内置回退、恶意文件跳过、缓存与显示名覆盖。
 * 边界：使用包内注入的 CatalogSource，不启动游戏或加载 DLL；仅核对仓库内随包分片清单与真实磁盘文件一致。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CompanyCatalogOverridesPolicyV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;

class CompanyCatalogSettingsTest {
  private static final String BASE = "data/config/sector_bourse/company_catalog.csv";
  private static final String DIRECTORY = "data/config/sector_bourse/company_catalog.d/";

  @Test
  void productionCandidatesUseFixedBuiltinManifestAndDeterministicExternalNames() {
    List<String> builtin = CompanyCatalogSettings.catalogCandidatesForMod("sector_bourse");
    assertEquals(54, builtin.size());
    assertTrue(builtin.contains(DIRECTORY + "ArcLightBureau.csv"));
    assertTrue(builtin.contains(DIRECTORY + "Mayasuran Navy.csv"));
    assertTrue(builtin.contains(DIRECTORY + "sector_bourse.csv"));

    assertEquals(
        Arrays.asList(
            DIRECTORY + "External Space Mod.csv",
            DIRECTORY + "external space mod.csv",
            DIRECTORY + "external-space-mod.csv",
            DIRECTORY + "external_space_mod.csv"),
        CompanyCatalogSettings.catalogCandidatesForMod("External Space Mod"));
    assertTrue(CompanyCatalogSettings.catalogCandidatesForMod("../Evil").isEmpty());
  }

  @Test
  void onlyHostResourceNotFoundFailureIsTreatedAsAbsentCandidate() {
    assertTrue(
        CompanyCatalogSettings.isMissingCatalogResource(
            new RuntimeException(
                "Error loading [data/config/sector_bourse/company_catalog.d/A.csv] "
                    + "resource, not found in [/mods/a]")));
    assertFalse(
        CompanyCatalogSettings.isMissingCatalogResource(
            new RuntimeException("malformed company catalog")));
    assertFalse(CompanyCatalogSettings.isMissingCatalogResource(null));
  }

  @Test
  void fixedBuiltinManifestMatchesEveryCheckedInCatalogFragment() throws Exception {
    Path directory =
        Paths.get("mod", "sector_bourse", "data", "config", "sector_bourse", "company_catalog.d");
    List<String> onDisk = new ArrayList<String>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.csv")) {
      for (Path entry : stream) {
        onDisk.add(entry.getFileName().toString());
      }
    }
    Collections.sort(onDisk);

    List<String> declared = new ArrayList<String>();
    for (String path : CompanyCatalogSettings.catalogCandidatesForMod("sector_bourse")) {
      declared.add(path.substring(DIRECTORY.length()));
    }
    Collections.sort(declared);
    assertEquals(onDisk, declared);
  }

  @Test
  void loadsCoreAndOnlyEnabledThirdPartyWithBuiltinFallback() throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse", "EnabledMod")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("sector_bourse", DIRECTORY + "EnabledMod.csv", rows(row("EnabledMod", "fallback")))
            .put(
                "sector_bourse",
                DIRECTORY + "DisabledMod.csv",
                rows(row("DisabledMod", "disabled")));

    assertEquals(
        Arrays.asList("base", "own", "fallback"), ids(CompanyCatalogSettings.readEntries(source)));
  }

  @Test
  void externalEnabledModFileTakesPriorityOverBuiltinFallback() throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse", "ExternalMod")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("ExternalMod", DIRECTORY + "ExternalMod.csv", rows(row("ExternalMod", "external")))
            .put(
                "sector_bourse",
                DIRECTORY + "ExternalMod.csv",
                rows(row("ExternalMod", "builtin")));

    List<CompanyCatalogEntryV1> entries = CompanyCatalogSettings.readEntries(source);
    assertEquals(Arrays.asList("base", "own", "external"), ids(entries));
    assertEquals(1, source.loadedKeysWithPrefix("ExternalMod|"));
    assertEquals(0, source.loadedKeysWithPrefix("sector_bourse|" + DIRECTORY + "ExternalMod"));
  }

  @Test
  void externalVariantFileTakesPriorityAndBuiltinFallbackForSpaceContainingModIds()
      throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse", "External Space Mod", "Builtin Space Mod")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put(
                "External Space Mod",
                DIRECTORY + "external-space-mod.csv",
                rows(row("External Space Mod", "externalSpace")))
            .put(
                "sector_bourse",
                DIRECTORY + "External Space Mod.csv",
                rows(row("External Space Mod", "builtinShadowed")))
            .put(
                "sector_bourse",
                DIRECTORY + "Builtin_Space_Mod.csv",
                rows(row("Builtin Space Mod", "builtinSpace")));

    List<CompanyCatalogEntryV1> entries = CompanyCatalogSettings.readEntries(source);
    assertEquals(Arrays.asList("base", "own", "externalSpace", "builtinSpace"), ids(entries));
    assertEquals("External Space Mod", entries.get(2).sourceModId());
    assertEquals("Builtin Space Mod", entries.get(3).sourceModId());
    assertEquals(1, source.loadedKeysWithPrefix("External Space Mod|"));
    assertEquals(
        1, source.loadedKeysWithPrefix("sector_bourse|" + DIRECTORY + "Builtin_Space_Mod"));
    assertFalse(ids(entries).contains("builtinShadowed"));
  }

  @Test
  void normalizedVariantsMatchUniqueCanonicalSourceWithoutRewritingIdentity() throws Exception {
    for (String enabledModId :
        Arrays.asList("Mayasuran-Navy", "mayasuran_navy", "mayasurannavy", "MAYASURAN.NAVY")) {
      FakeSource source =
          new FakeSource()
              .enabled("sector_bourse", enabledModId)
              .put("sector_bourse", BASE, rows(row("vanilla", "base")))
              .put(
                  "sector_bourse",
                  DIRECTORY + "sector_bourse.csv",
                  rows(row("sector_bourse", "own")))
              .put(
                  "sector_bourse",
                  DIRECTORY + "Mayasuran_Navy.csv",
                  rows(row("Mayasuran Navy", "maya")));

      List<CompanyCatalogEntryV1> entries = CompanyCatalogSettings.readEntries(source);
      assertEquals(Arrays.asList("base", "own", "maya"), ids(entries));
      CompanyCatalogEntryV1 matched = entries.get(2);
      assertEquals("Mayasuran Navy", matched.sourceModId());
      assertEquals("company.maya", matched.companyId());
      assertEquals("profile.maya", matched.profileId());
    }
  }

  @Test
  void exactCanonicalMatchWinsOverNormalizedVariant() throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse", "Mayasuran Navy")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put(
                "sector_bourse",
                DIRECTORY + "Mayasuran Navy.csv",
                rows(row("Mayasuran Navy", "exact")))
            .put(
                "sector_bourse",
                DIRECTORY + "Mayasuran_Navy.csv",
                rows(row("Mayasuran-Navy", "variant")));

    assertEquals(
        Arrays.asList("base", "own", "exact"), ids(CompanyCatalogSettings.readEntries(source)));
  }

  @Test
  void hmiAndHmiBrightonNeverCrossMatchByNormalizedKey() throws Exception {
    FakeSource hmiOnly =
        new FakeSource()
            .enabled("sector_bourse", "HMI")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("sector_bourse", DIRECTORY + "HMI.csv", rows(row("HMI", "hmi")))
            .put(
                "sector_bourse",
                DIRECTORY + "HMI_brighton.csv",
                rows(row("HMI_brighton", "hmiBrighton")));
    assertEquals(
        Arrays.asList("base", "own", "hmi"), ids(CompanyCatalogSettings.readEntries(hmiOnly)));

    FakeSource brightonVariant =
        new FakeSource()
            .enabled("sector_bourse", "HMI-brighton")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("sector_bourse", DIRECTORY + "HMI.csv", rows(row("HMI", "hmi")))
            .put(
                "sector_bourse",
                DIRECTORY + "HMI_brighton.csv",
                rows(row("HMI_brighton", "hmiBrighton")));
    assertEquals(
        Arrays.asList("base", "own", "hmiBrighton"),
        ids(CompanyCatalogSettings.readEntries(brightonVariant)));
  }

  @Test
  void ambiguousNormalizedEnabledIdsAndCandidateSourcesAreSkipped() throws Exception {
    FakeSource enabledCollision =
        new FakeSource()
            .enabled("sector_bourse", "Mayasuran Navy", "Mayasuran-Navy")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put(
                "sector_bourse",
                DIRECTORY + "MayasuranNavy.csv",
                rows(row("MayasuranNavy", "ambiguousEnabled")));
    assertEquals(
        Arrays.asList("base", "own"), ids(CompanyCatalogSettings.readEntries(enabledCollision)));

    FakeSource candidateCollision =
        new FakeSource()
            .enabled("sector_bourse", "MayasuranNavy")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put(
                "sector_bourse",
                DIRECTORY + "Mayasuran Navy.csv",
                rows(row("Mayasuran Navy", "candidateOne")))
            .put(
                "sector_bourse",
                DIRECTORY + "Mayasuran-Navy.csv",
                rows(row("Mayasuran-Navy", "candidateTwo")));
    assertEquals(
        Arrays.asList("base", "own"), ids(CompanyCatalogSettings.readEntries(candidateCollision)));
  }

  @Test
  void unsafeAndMismatchedThirdPartyFilesAreSkippedWithoutBreakingCore() throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled(
                "../Evil",
                "Bad/Mod",
                "MismatchMod",
                "MalformedMod",
                "MixedMod",
                "BadTickerMod",
                "GoodMod")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("sector_bourse", DIRECTORY + "MismatchMod.csv", rows(row("OtherMod", "mismatch")))
            .put(
                "sector_bourse", DIRECTORY + "MalformedMod.csv", rows(malformedRow("MalformedMod")))
            .put(
                "sector_bourse",
                DIRECTORY + "MixedMod.csv",
                rows(row("MixedMod", "mixedOne"), row("OtherMod", "mixedTwo")))
            .put(
                "sector_bourse",
                DIRECTORY + "BadTickerMod.csv",
                rows(row("BadTickerMod", "bad-ticker").put("Ticker", "bad")))
            .put("sector_bourse", DIRECTORY + "GoodMod.csv", rows(row("GoodMod", "good")));

    assertEquals(
        Arrays.asList("base", "own", "good"), ids(CompanyCatalogSettings.readEntries(source)));
  }

  @Test
  void unsafeEnabledModIdsCannotNormalizeMatchValidCatalog() throws Exception {
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse", "Good/Mod", " GoodMod", "Good..Mod", "Good\uFF0FMod")
            .put("sector_bourse", BASE, rows(row("vanilla", "base")))
            .put(
                "sector_bourse", DIRECTORY + "sector_bourse.csv", rows(row("sector_bourse", "own")))
            .put("sector_bourse", DIRECTORY + "GoodMod.csv", rows(row("GoodMod", "good")));

    assertEquals(Arrays.asList("base", "own"), ids(CompanyCatalogSettings.readEntries(source)));
  }

  @Test
  void cacheReusesValueUntilInvalidatedAndRejectsAfterClose() {
    AtomicInteger loads = new AtomicInteger();
    CompanyCatalogV1 value = CompanyCatalogV1.empty();
    CompanyCatalogSettings.CacheV1 cache =
        new CompanyCatalogSettings.CacheV1(
            () -> {
              loads.incrementAndGet();
              return value;
            });

    assertSame(value, cache.load());
    assertSame(value, cache.load());
    assertEquals(1, loads.get());
    cache.invalidate();
    assertSame(value, cache.load());
    assertEquals(2, loads.get());
    CompanyCatalogV1 runtime = CompanyCatalogV1.empty();
    cache.installRuntime(runtime);
    cache.invalidate();
    assertEquals(runtime.entries(), cache.load().entries());
    assertEquals(2, loads.get());
    cache.close();
    assertTrue(cache.isClosed());
    assertThrows(IllegalStateException.class, cache::load);
  }

  @Test
  void clearingRuntimeCatalogForcesCanonicalAndDisplayReloadFromStaticSources() {
    AtomicInteger loads = new AtomicInteger();
    CompanyCatalogV1 staticValue = CompanyCatalogV1.empty();
    CompanyCatalogV1 runtime = CompanyCatalogV1.empty();
    CompanyCatalogSettings.CacheV1 cache =
        new CompanyCatalogSettings.CacheV1(
            () -> {
              loads.incrementAndGet();
              return staticValue;
            });
    cache.installRuntime(runtime);
    assertSame(runtime, cache.loadCanonical());

    // 恢复失败后旧 live handle 已关闭，候选目录不能继续命中；下一次 canonical 与展示读取
    // 都必须重新走各自 loader，防止把未提交条目留给后续恢复或 UI。
    cache.clearRuntimeCatalog();
    assertSame(staticValue, cache.loadCanonical());
    assertSame(staticValue, cache.load());
    assertEquals(2, loads.get());

    cache.close();
    cache.clearRuntimeCatalog();
    assertTrue(cache.isClosed());
  }

  @Test
  void displayNameOverridesStillApplyByCompanyIdWithoutMutatingInput() {
    CompanyCatalogEntryV1 original =
        new CompanyCatalogEntryV1(
            "company.a",
            "profile.a",
            "sector_bourse",
            "player",
            "civil",
            "原名",
            "Original",
            "AAA",
            "DEFAULT_FACTION_TEMPLATE",
            "PUBLIC");
    List<CompanyCatalogEntryV1> overridden =
        CompanyCatalogSettings.applyOverrides(
            Collections.singletonList(original), Collections.singletonMap("company.a", "蓝海一号"));

    assertEquals("蓝海一号", overridden.get(0).displayName("zh-Hans"));
    assertEquals("原名", original.displayName("zh-Hans"));
    assertEquals("Original", original.displayName("en-US"));
  }

  @Test
  void canonicalReadAndRuntimeDisplayProjectionKeepOverridesOutOfIdentityPath() throws Exception {
    // 夹具行默认用 key 的散列截断生成 Ticker，两个 key 可能碰撞；目录构造会正确拒绝重复
    // Ticker，所以这里显式给两条记录不同的稳定代码，确保测试只验证 display override 分流。
    JSONObject baseRow = row("vanilla", "base");
    baseRow.put("Ticker", "BSE");
    JSONObject ownRow = row("sector_bourse", "own");
    ownRow.put("Ticker", "OWN");
    FakeSource source =
        new FakeSource()
            .enabled("sector_bourse")
            .put("sector_bourse", BASE, rows(baseRow))
            .put("sector_bourse", DIRECTORY + "sector_bourse.csv", rows(ownRow));
    CompanyCatalogV1 canonical = CompanyCatalogSettings.readCanonical(source);
    assertEquals(2, canonical.entries().size());
    assertFalse(canonical.entries().get(0).displayNameOverride().isPresent());
    assertFalse(canonical.entries().get(1).displayNameOverride().isPresent());

    // 若运行时目录携带 display override，展示投影前必须先剥离该显示字段，并完整保留
    // companyId、来源和业务状态，使用户清空覆盖后 UI 能回到 CSV 名称且身份摘要不漂移。
    CompanyCatalogEntryV1 original = canonical.entries().get(0);
    CompanyCatalogEntryV1 overridden = original.withDisplayNameOverride("旧显示名");
    List<CompanyCatalogEntryV1> stripped =
        CompanyCatalogSettings.stripDisplayNameOverrides(Arrays.asList(overridden));
    // DTO 没有值相等重载，这里逐项核对会影响身份摘要和双语回退的字段。
    assertEquals(original.companyId(), stripped.get(0).companyId());
    assertEquals(original.profileId(), stripped.get(0).profileId());
    assertEquals(original.ticker(), stripped.get(0).ticker());
    assertEquals(original.runtimeState(), stripped.get(0).runtimeState());
    assertEquals(original.displayName("zh-Hans"), stripped.get(0).displayName("zh-Hans"));
    assertEquals(original.displayName("en-US"), stripped.get(0).displayName("en-US"));
    assertFalse(stripped.get(0).displayNameOverride().isPresent());
  }

  @Test
  void safeTokenRulesAllowExactModIdsWithSpacesAndRejectUnsafePaths() {
    assertTrue(CompanyCatalogSettings.isSafeToken("Third.Party-1_x"));
    assertTrue(CompanyCatalogSettings.isSafeToken("Mayasuran Navy"));
    assertTrue(CompanyCatalogSettings.isSafeToken("Mod With Space"));
    assertFalse(CompanyCatalogSettings.isSafeToken(null));
    assertFalse(CompanyCatalogSettings.isSafeToken(""));
    assertFalse(CompanyCatalogSettings.isSafeToken(" LeadingSpace"));
    assertFalse(CompanyCatalogSettings.isSafeToken("TrailingSpace "));
    assertFalse(CompanyCatalogSettings.isSafeToken("."));
    assertFalse(CompanyCatalogSettings.isSafeToken(".."));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad..Name"));
    assertFalse(CompanyCatalogSettings.isSafeToken("../Evil"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad/Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad\\Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad<Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad>Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad:Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad\"Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad|Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad?Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad*Mod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad\tMod"));
    assertFalse(CompanyCatalogSettings.isSafeToken("Bad\nMod"));
    assertEquals("Mayasuran Navy", CompanyCatalogSettings.fileTokenForModId("Mayasuran Navy"));
    assertEquals("Mod With Space", CompanyCatalogSettings.fileTokenForModId("Mod With Space"));
    assertNull(CompanyCatalogSettings.fileTokenForModId("../Evil"));
    assertNull(CompanyCatalogSettings.fileTokenForModId("Bad/Mod"));
  }

  @Test
  void normalizationUsesNfkcCaseFoldingAndUnicodeLettersDigitsOnly() {
    assertEquals("mayasurannavy", CompanyCatalogSettings.normalizeModIdKey("Mayasuran Navy"));
    assertEquals("mayasurannavy", CompanyCatalogSettings.normalizeModIdKey("Mayasuran-Navy"));
    assertEquals("mayasurannavy", CompanyCatalogSettings.normalizeModIdKey("Mayasuran_Navy"));
    assertEquals("mayasurannavy", CompanyCatalogSettings.normalizeModIdKey("MayasuranNavy"));
    assertEquals(
        "mayasurannavy",
        CompanyCatalogSettings.normalizeModIdKey(
            "\uFF2D\uFF41\uFF59\uFF41\uFF53\uFF55\uFF52\uFF41\uFF4E \uFF2E\uFF41\uFF56\uFF59"));
    assertEquals("hmibrighton", CompanyCatalogSettings.normalizeModIdKey("HMI-brighton"));
    assertNotEquals(
        CompanyCatalogSettings.normalizeModIdKey("HMI"),
        CompanyCatalogSettings.normalizeModIdKey("HMI_brighton"));
    assertEquals("", CompanyCatalogSettings.normalizeModIdKey(null));

    assertTrue(CompanyCatalogSettings.isSafeModIdentity("HMI & Co"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("../Evil"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Bad/Mod"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Bad\\Mod"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity(" Leading"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Trailing "));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Bad..Name"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Bad:Mod"));
    assertFalse(CompanyCatalogSettings.isSafeModIdentity("Bad\uFF0FMod"));
  }

  private static JSONArray rows(JSONObject... rows) {
    JSONArray array = new JSONArray();
    for (JSONObject row : rows) {
      array.put(row);
    }
    return array;
  }

  private static JSONObject row(String sourceModId, String key) throws Exception {
    JSONObject row = new JSONObject();
    row.put("CompanyId", "company." + key);
    row.put("ProfileId", "profile." + key);
    row.put("SourceModId", sourceModId);
    row.put("FactionId", "faction." + key);
    row.put("CategoryId", "civil");
    row.put("ChineseName", "公司" + key);
    row.put("EnglishName", "Company " + key);
    row.put("Ticker", "T" + (Math.abs(key.hashCode() % 90) + 10));
    row.put("CatalogSource", "DEFAULT_FACTION_TEMPLATE");
    row.put("RuntimeState", "DORMANT");
    return row;
  }

  private static JSONObject malformedRow(String sourceModId) throws Exception {
    JSONObject row = row(sourceModId, "malformed");
    row.remove("Ticker");
    return row;
  }

  private static List<String> ids(List<CompanyCatalogEntryV1> entries) {
    List<String> ids = new ArrayList<String>();
    for (CompanyCatalogEntryV1 entry : entries) {
      ids.add(entry.companyId().substring("company.".length()));
    }
    return ids;
  }

  private static final class FakeSource implements CompanyCatalogSettings.CatalogSource {
    private final List<String> enabled = new ArrayList<String>();
    private final Map<String, JSONArray> files = new LinkedHashMap<String, JSONArray>();
    private final List<String> loaded = new ArrayList<String>();

    FakeSource enabled(String... modIds) {
      enabled.clear();
      enabled.addAll(Arrays.asList(modIds));
      return this;
    }

    FakeSource put(String modId, String relativePath, JSONArray rows) {
      files.put(key(modId, relativePath), rows);
      return this;
    }

    @Override
    public List<String> enabledModIds() {
      return new ArrayList<String>(enabled);
    }

    @Override
    public List<String> catalogCandidatePaths(String modId) {
      List<String> paths = new ArrayList<String>();
      String prefix = modId + "|" + DIRECTORY;
      for (String fileKey : files.keySet()) {
        if (!fileKey.startsWith(prefix)) {
          continue;
        }
        String relativePath = fileKey.substring(modId.length() + 1);
        String fileName = relativePath.substring(DIRECTORY.length());
        if (fileName.isEmpty()
            || fileName.indexOf('/') >= 0
            || fileName.indexOf('\\') >= 0
            || !fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
          continue;
        }
        paths.add(relativePath);
      }
      Collections.sort(paths);
      return paths;
    }

    @Override
    public JSONArray loadCsv(String relativePath, String modId) throws Exception {
      String key = key(modId, relativePath);
      loaded.add(key);
      JSONArray rows = files.get(key);
      if (rows == null) {
        throw new IOException("missing fake catalog: " + key);
      }
      return rows;
    }

    @Override
    public JSONArray loadOptionalCsv(String relativePath, String modId) throws Exception {
      String key = key(modId, relativePath);
      JSONArray rows = files.get(key);
      if (rows != null) {
        loaded.add(key);
      }
      return rows;
    }

    @Override
    public List<CompanyCatalogEntryV1> validateFile(List<CompanyCatalogEntryV1> entries) {
      for (CompanyCatalogEntryV1 entry : entries) {
        if (!entry.ticker().matches("[A-Z0-9]{2,5}")) {
          throw new IllegalArgumentException("invalid fake ticker: " + entry.ticker());
        }
      }
      return entries;
    }

    @Override
    public CompanyCatalogOverridesPolicyV1 loadOverrides() {
      return null;
    }

    int loadedKeysWithPrefix(String prefix) {
      int count = 0;
      for (String value : loaded) {
        if (value.startsWith(prefix)) {
          count++;
        }
      }
      return count;
    }

    private static String key(String modId, String relativePath) {
      return modId + "|" + relativePath;
    }
  }
}
