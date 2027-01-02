/*
 * 职责：保护语言清单发现、canonical 英文、简体中文、任意新增 locale 与逐键回退。
 * 关键不变量：运行期语言集合只由 catalog.json 决定；英文缺键不可被翻译补位；locale 不改变业务数据。
 * 失败诊断：优先检查 catalog schema、locale 规范化、资源 schema、重复 key 和回退链实现。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.ui.localization.CompanyNameLocalePacksV1;
import org.sectorbourse.ui.localization.UiLocale;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiLocalizationException;
import org.sectorbourse.ui.localization.UiLocalizationLoader;
import org.sectorbourse.ui.localization.UiMessage;
import org.sectorbourse.ui.localization.UiResolvedText;

class UiLocalizationTest {
  @Test
  void translatedTradeOptionFormatsPreserveArgumentTypesAndOrder() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();

    for (String locale : new String[] {UiLocale.CANONICAL, UiLocale.SIMPLIFIED_CHINESE}) {
      assertDoesNotThrow(
          () ->
              String.format(
                  Locale.ROOT,
                  catalog.resolve(locale, "sxb.ui.order.stop_sell_one").text(),
                  1L,
                  "5.00"));
    }
  }

  @Test
  void injectedReaderLoadsLocalizationWithoutClasspathAccess() {
    final String root = "data/config/sector_bourse/i18n/";
    Map<String, String> resources = new HashMap<String, String>();
    resources.put(
        root + "catalog.json",
        "{\"schema\":\"sector_bourse.i18n.catalog.v1\",\"fallbackLocale\":\"en-US\","
            + "\"locales\":[\"en-US\",\"zh-Hans\",\"fr-FR\"]}");
    resources.put(
        root + "en-US/manifest.json",
        "{\"schema\":\"sector_bourse.i18n.manifest.v1\",\"locale\":\"en-US\","
            + "\"fallbackLocale\":\"en-US\",\"fragments\":[\"common.json\"]}");
    resources.put(
        root + "en-US/common.json",
        "{\"schema\":\"sector_bourse.i18n.v1\",\"locale\":\"en-US\","
            + "\"fallbackLocale\":\"en-US\",\"messages\":{"
            + "\"sxb.test.message.injected\":{\"text\":\"English\"}}}");
    resources.put(
        root + "zh-Hans/manifest.json",
        "{\"schema\":\"sector_bourse.i18n.manifest.v1\",\"locale\":\"zh-Hans\","
            + "\"fallbackLocale\":\"en-US\",\"fragments\":[\"common.json\"]}");
    resources.put(
        root + "zh-Hans/common.json",
        "{\"schema\":\"sector_bourse.i18n.v1\",\"locale\":\"zh-Hans\","
            + "\"fallbackLocale\":\"en-US\",\"messages\":{"
            + "\"sxb.test.message.injected\":{\"text\":\"中文\"}}}");
    resources.put(
        root + "fr-FR/manifest.json",
        "{\"schema\":\"sector_bourse.i18n.manifest.v1\",\"locale\":\"fr-FR\","
            + "\"fallbackLocale\":\"en-US\",\"fragments\":[\"common.json\"]}");
    resources.put(
        root + "fr-FR/common.json",
        "{\"schema\":\"sector_bourse.i18n.v1\",\"locale\":\"fr-FR\","
            + "\"fallbackLocale\":\"en-US\",\"messages\":{"
            + "\"sxb.test.message.injected\":{\"text\":\"Francais\"}}}");

    UiLocalizationCatalog catalog = UiLocalizationLoader.load(resources::get);

    assertEquals(
        "English", catalog.resolve(UiLocale.CANONICAL, "sxb.test.message.injected").text());
    assertEquals(
        "中文", catalog.resolve(UiLocale.SIMPLIFIED_CHINESE, "sxb.test.message.injected").text());
    UiResolvedText french = catalog.resolve("fr-FR", "sxb.test.message.injected");
    assertEquals("fr-FR", french.resolvedLocale());
    assertEquals(0, french.fallbackDepth());
    assertEquals("Francais", french.text());
    assertTrue(catalog.supportedLocales().contains("fr-FR"));
  }

  @Test
  void catalogRejectsMissingCanonicalDuplicateAndNonCanonicalLocales() {
    final String root = "data/config/sector_bourse/i18n/";
    Map<String, String> missingCanonical = new HashMap<String, String>();
    missingCanonical.put(
        root + "catalog.json",
        "{\"schema\":\"sector_bourse.i18n.catalog.v1\",\"fallbackLocale\":\"en-US\","
            + "\"locales\":[\"zh-Hans\"]}");
    UiLocalizationException canonicalFailure =
        assertThrows(
            UiLocalizationException.class, () -> UiLocalizationLoader.load(missingCanonical::get));
    assertTrue(canonicalFailure.getMessage().contains("canonical"));

    Map<String, String> duplicate = new HashMap<String, String>();
    duplicate.put(
        root + "catalog.json",
        "{\"schema\":\"sector_bourse.i18n.catalog.v1\",\"fallbackLocale\":\"en-US\","
            + "\"locales\":[\"en-US\",\"en-US\"]}");
    assertThrows(UiLocalizationException.class, () -> UiLocalizationLoader.load(duplicate::get));

    Map<String, String> nonCanonical = new HashMap<String, String>();
    nonCanonical.put(
        root + "catalog.json",
        "{\"schema\":\"sector_bourse.i18n.catalog.v1\",\"fallbackLocale\":\"en-US\","
            + "\"locales\":[\"en-US\",\"fr-fr\"]}");
    assertThrows(UiLocalizationException.class, () -> UiLocalizationLoader.load(nonCanonical::get));
  }

  @Test
  void catalogListedLocaleWithoutResourcesFailsClosed() {
    final String root = "data/config/sector_bourse/i18n/";
    Map<String, String> resources = new HashMap<String, String>();
    resources.put(
        root + "catalog.json",
        "{\"schema\":\"sector_bourse.i18n.catalog.v1\",\"fallbackLocale\":\"en-US\","
            + "\"locales\":[\"en-US\",\"fr-FR\"]}");
    resources.put(
        root + "en-US/manifest.json",
        "{\"schema\":\"sector_bourse.i18n.manifest.v1\",\"locale\":\"en-US\","
            + "\"fallbackLocale\":\"en-US\",\"fragments\":[\"common.json\"]}");
    resources.put(
        root + "en-US/common.json",
        "{\"schema\":\"sector_bourse.i18n.v1\",\"locale\":\"en-US\","
            + "\"fallbackLocale\":\"en-US\",\"messages\":{"
            + "\"sxb.test.message.injected\":{\"text\":\"English\"}}}");

    UiLocalizationException failure =
        assertThrows(
            UiLocalizationException.class, () -> UiLocalizationLoader.load(resources::get));
    assertTrue(failure.getMessage().contains("fr-FR/manifest.json"));
  }

  @Test
  void localeAliasesAndUnknownLocaleFallbackAreExplicit() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();

    assertEquals(UiLocale.SIMPLIFIED_CHINESE, UiLocale.normalizeOrNull("zh_CN"));
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, UiLocale.normalizeOrNull("zh"));
    assertEquals(UiLocale.CANONICAL, UiLocale.normalizeOrNull("English"));
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, UiLocale.normalizeOrNull("简体中文"));
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, UiLocale.resolveAutoLocale("en_US", "zh-Hans"));
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, UiLocale.resolveAutoLocale("zh_CN", "en-US"));
    assertEquals("ja-JP", UiLocale.resolveAutoLocale("ja_JP", ""));
    assertEquals("ja-JP", UiLocale.resolveAutoLocale("en_US", "ja-JP"));
    assertEquals(UiLocale.CANONICAL, UiLocale.resolveAutoLocale("en_US", "en-US"));
    assertEquals(UiLocale.CANONICAL, UiLocale.resolveAutoLocale("", ""));
    assertEquals("总览", catalog.resolve("zh_CN", "sxb.ui.nav.overview").text());

    UiResolvedText unknown = catalog.resolve("fr-FR", "sxb.ui.nav.overview");
    assertEquals("fr-FR", unknown.requestedLocale());
    assertEquals(UiLocale.CANONICAL, unknown.resolvedLocale());
    assertTrue(unknown.usedFallback());
    assertEquals(1, unknown.fallbackDepth());
    assertEquals("Overview", unknown.text());

    UiResolvedText traditional = catalog.resolve("zh-Hant", "sxb.ui.nav.overview");
    assertEquals(UiLocale.CANONICAL, traditional.resolvedLocale());
    assertEquals("Overview", traditional.text());
  }

  @Test
  void regionalChineseTagNormalizesToFirstClassChinese() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();

    UiResolvedText regional = catalog.resolve("zh-Hans-CN", "sxb.ui.nav.overview");
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, regional.requestedLocale());
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, regional.resolvedLocale());
    assertEquals(0, regional.fallbackDepth());
    assertEquals("总览", regional.text());
    assertEquals("zh-Hans", UiLocale.parentOrNull("zh-Hans-CN"));
  }

  @Test
  void companyDisplayNamesResolveThroughInstalledLocalePacksAndFallbackForDynamicCompanies() {
    CompanyNameLocalePacksV1.install(UiLocalizationLoader.loadDefault());
    CompanyCatalogEntryV1 curated =
        new CompanyCatalogEntryV1(
            "company.v1.c49a6ec244a4898c612340511f76dfc69c9b9b1faed2a3da8e9f8b958c7b67d7",
            "company.sector.red_stripe.heavy_industry",
            "Red_stripe",
            "red_stripe",
            "industry",
            "旧基础名",
            "Old Base Name",
            "TIG",
            "CURATED_DEFAULT",
            "DORMANT");
    assertEquals("旧基础名", curated.displayName("zh-Hans"));
    assertEquals("Old Base Name", curated.displayName("en-US"));
    assertEquals(
        "圣约工业集团",
        CompanyNameLocalePacksV1.resolve(
            curated.companyId(), "zh-Hans", curated.chineseName(), curated.englishName()));
    assertEquals(
        "Testament Industrial Group",
        CompanyNameLocalePacksV1.resolve(
            curated.companyId(), "en-US", curated.chineseName(), curated.englishName()));

    CompanyCatalogEntryV1 dynamic =
        new CompanyCatalogEntryV1(
            "company.v1.dynamic-not-installed",
            "company.sector.dynamic.heavy_industry",
            "DynamicMod",
            "dynamic",
            "industry",
            "动态公司",
            "Dynamic Company",
            "DYN",
            "RUNTIME_GENERATED",
            "ELIGIBLE_UNLISTED");
    assertEquals("动态公司", dynamic.displayName("zh-Hans"));
    assertEquals("Dynamic Company", dynamic.displayName("en-US"));
  }

  @Test
  void missingTranslatedKeyFallsBackPerKeyWhileOtherKeysStayTranslated() {
    UiLocalizationCatalog catalog =
        UiLocalizationCatalog.builder()
            .add(
                UiLocale.CANONICAL,
                "sxb.test.message.fallback",
                UiMessage.simple("English fallback", 32))
            .add(UiLocale.SIMPLIFIED_CHINESE, "sxb.test.message.exact", UiMessage.simple("中文", 32))
            .build();

    UiResolvedText fallback =
        catalog.resolve(UiLocale.SIMPLIFIED_CHINESE, "sxb.test.message.fallback");
    assertTrue(fallback.usedFallback());
    assertEquals("English fallback", fallback.text());
  }

  @Test
  void regionalLocaleFallsBackToParentThenCanonicalPerKey() {
    UiLocalizationCatalog catalog =
        UiLocalizationCatalog.builder()
            .add(
                UiLocale.CANONICAL,
                "sxb.test.message.parent",
                UiMessage.simple("English parent", 32))
            .add(
                UiLocale.CANONICAL,
                "sxb.test.message.canonical",
                UiMessage.simple("English canonical", 32))
            .add("fr", "sxb.test.message.parent", UiMessage.simple("Francais parent", 32))
            .add("fr-CA", "sxb.test.message.regional", UiMessage.simple("Francais regional", 32))
            .build();

    UiResolvedText parent = catalog.resolve("fr-CA", "sxb.test.message.parent");
    assertEquals("fr", parent.resolvedLocale());
    assertEquals(1, parent.fallbackDepth());
    assertEquals("Francais parent", parent.text());

    UiResolvedText canonical = catalog.resolve("fr-CA", "sxb.test.message.canonical");
    assertEquals(UiLocale.CANONICAL, canonical.resolvedLocale());
    assertEquals(2, canonical.fallbackDepth());
    assertEquals("English canonical", canonical.text());

    assertEquals("Francais regional", catalog.resolve("fr-CA", "sxb.test.message.regional").text());
  }

  @Test
  void duplicateInvalidAndMissingCanonicalKeysAreRejected() {
    UiLocalizationCatalog.Builder builder =
        UiLocalizationCatalog.builder()
            .add(UiLocale.CANONICAL, "sxb.test.message.valid", UiMessage.simple("Valid", 20));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            builder.add(
                UiLocale.CANONICAL, "sxb.test.message.valid", UiMessage.simple("Duplicate", 20)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            builder.add(
                UiLocale.CANONICAL,
                "SXB.display.text.display",
                UiMessage.simple("Not a stable key", 32)));
    assertThrows(
        IllegalArgumentException.class,
        () -> builder.add("bad locale!", "sxb.test.message.other", UiMessage.simple("Text", 20)));

    UiLocalizationCatalog catalog = builder.build();
    assertThrows(
        UiLocalizationException.class,
        () -> catalog.resolve(UiLocale.CANONICAL, "sxb.test.message.missing"));
  }
}
