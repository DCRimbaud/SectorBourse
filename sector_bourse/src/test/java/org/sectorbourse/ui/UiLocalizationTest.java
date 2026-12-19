/*
 * 职责：保护 canonical 英文、简体中文、未知 locale 和逐键回退的资源解析行为。
 * 关键不变量：英文缺键不可被中文补位掩盖；回退深度与实际区域一致；locale 不改变业务数据。
 * 失败诊断：优先检查资源 schema、重复 key、占位符和回退链实现。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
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

    UiLocalizationCatalog catalog = UiLocalizationLoader.load(resources::get);

    assertEquals(
        "English", catalog.resolve(UiLocale.CANONICAL, "sxb.test.message.injected").text());
    assertEquals(
        "中文", catalog.resolve(UiLocale.SIMPLIFIED_CHINESE, "sxb.test.message.injected").text());
  }

  @Test
  void canonicalAndTranslatedResourcesCoverEveryUiKey() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();
    Set<String> referenced = referencedKeys();
    Set<String> english = new HashSet<String>(catalog.keys(UiLocale.CANONICAL));
    Set<String> chinese = new HashSet<String>(catalog.keys(UiLocale.SIMPLIFIED_CHINESE));

    assertTrue(english.containsAll(referenced), "English is missing a referenced UI key");
    assertEquals(english, chinese);
    for (String key : referenced) {
      UiResolvedText text = catalog.resolve(UiLocale.CANONICAL, key);
      assertFalse(text.text().trim().isEmpty());
      assertFalse(text.usedFallback());
      assertTrue(text.text().codePointCount(0, text.text().length()) <= text.message().maxLength());
      UiResolvedText translated = catalog.resolve(UiLocale.SIMPLIFIED_CHINESE, key);
      assertFalse(translated.usedFallback());
      assertFalse(translated.text().trim().isEmpty());
    }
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
    assertEquals(UiLocale.CANONICAL, UiLocale.resolveAutoLocale("en_US", "en-US"));
    assertEquals(UiLocale.CANONICAL, UiLocale.resolveAutoLocale("", ""));
    assertEquals("总览", catalog.resolve("zh_CN", UiResourceKeys.NAV_OVERVIEW).text());

    UiResolvedText unknown = catalog.resolve("fr-FR", UiResourceKeys.NAV_OVERVIEW);
    assertEquals("fr-FR", unknown.requestedLocale());
    assertEquals(UiLocale.CANONICAL, unknown.resolvedLocale());
    assertTrue(unknown.usedFallback());
    assertEquals(1, unknown.fallbackDepth());
    assertEquals("Overview", unknown.text());

    UiResolvedText traditional = catalog.resolve("zh-Hant", UiResourceKeys.NAV_OVERVIEW);
    assertEquals(UiLocale.CANONICAL, traditional.resolvedLocale());
    assertEquals("Overview", traditional.text());
  }

  @Test
  void regionalChineseTagNormalizesToFirstClassChinese() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();

    UiResolvedText regional = catalog.resolve("zh-Hans-CN", UiResourceKeys.NAV_OVERVIEW);
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, regional.requestedLocale());
    assertEquals(UiLocale.SIMPLIFIED_CHINESE, regional.resolvedLocale());
    assertEquals(0, regional.fallbackDepth());
    assertEquals("总览", regional.text());
    assertEquals("zh-Hans", UiLocale.parentOrNull("zh-Hans-CN"));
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

  private static Set<String> referencedKeys() {
    Set<String> keys = new HashSet<String>();
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      keys.add(workspace.labelKey());
      keys.add(workspace.emptyStateKey());
      keys.addAll(tableHeaderKeys(workspace));
    }
    for (CommandDescriptor command : UiCommandCatalog.commandBar()) {
      keys.add(command.labelKey());
      keys.add(command.accessibilityKey());
      if (command.disabledReasonKey().isPresent()) {
        keys.add(command.disabledReasonKey().get());
      }
    }
    keys.add(UiResourceKeys.STATUS_PRODUCT_STAGE);
    keys.add(UiResourceKeys.STATUS_GENERATION);
    keys.add(UiResourceKeys.STATUS_COMMITTED_TICK);
    keys.add(UiResourceKeys.STATUS_SAVE_STATE);
    keys.add(UiResourceKeys.STATUS_DATA_AGE);
    keys.add(UiResourceKeys.STATUS_READ_ONLY);
    keys.add(UiResourceKeys.STATUS_WRITABLE);
    keys.add(UiResourceKeys.STATUS_RECOVERY);
    keys.add(UiResourceKeys.STATE_LOADING);
    keys.add(UiResourceKeys.STATE_READ_ONLY);
    keys.add(UiResourceKeys.STATE_RECOVERY);
    keys.add(UiResourceKeys.STATE_ERROR);
    keys.add(UiResourceKeys.STATE_INCONSISTENT_SNAPSHOT);
    keys.add(UiResourceKeys.ERROR_READ_FAILED);
    keys.add(UiResourceKeys.ERROR_STALE_SNAPSHOT);
    keys.add(UiResourceKeys.ERROR_LOCALE_FALLBACK);
    keys.add(UiResourceKeys.ERROR_RECOVERY_REQUIRED);
    keys.add(UiResourceKeys.ERROR_INCONSISTENT_SNAPSHOT);
    keys.add(UiResourceKeys.ERROR_INCONSISTENT_SNAPSHOT_DETAIL);
    keys.add(UiResourceKeys.COMMAND_DISABLED_READ_ONLY);
    keys.add(UiResourceKeys.DIAGNOSTIC_TITLE);
    keys.add(UiResourceKeys.DIAGNOSTIC_LOCALE_REQUESTED);
    keys.add(UiResourceKeys.DIAGNOSTIC_LOCALE_RESOLVED);
    keys.add(UiResourceKeys.DIAGNOSTIC_LOCALE_FALLBACK_DEPTH);
    keys.add(UiResourceKeys.DIAGNOSTIC_LOCALE_MISSING_COUNT);
    keys.add(UiResourceKeys.DIAGNOSTIC_EXPORT_READY);
    keys.add(UiResourceKeys.DIAGNOSTIC_SNAPSHOT_HASH);
    keys.add(UiResourceKeys.DIAGNOSTIC_SOURCE_OWNER);
    keys.add(UiResourceKeys.DIAGNOSTIC_SOURCE_VERSION);
    keys.add(UiResourceKeys.DIAGNOSTIC_GAME_DAY);
    keys.add(UiResourceKeys.DIAGNOSTIC_RECORD_HASH);
    return keys;
  }

  private static Set<String> tableHeaderKeys(WorkspaceId workspace) {
    Set<String> keys = new HashSet<String>();
    List<TableColumnSpec> columns = UiTableCatalog.columnsFor(workspace);
    for (TableColumnSpec column : columns) {
      keys.add(column.headerKey());
    }
    return keys;
  }
}
