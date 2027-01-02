/*
 * 职责：验证 LunaLib 单选项的本地化键覆盖、标签唯一性、逗号约束以及跨语言保存值还原。
 * 边界：使用内存中的只读语言目录，不加载游戏、LunaLib 或玩家配置。
 * 失败语义：任一语言缺少选项键、标签重复、含逗号或第三语言标签不能还原稳定值时直接失败。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiLocalizationLoader;
import org.sectorbourse.ui.localization.UiMessage;

class LunaSettingsChoiceLabelsV1Test {
  @Test
  void everyLocaleCoversUniqueCommaFreeRadioLabels() {
    UiLocalizationCatalog catalog = UiLocalizationLoader.loadDefault();
    for (String fieldId : LunaSettingsChoiceLabelsV1.fieldIds()) {
      List<String> keys = LunaSettingsChoiceLabelsV1.optionKeys(fieldId);
      assertFalse(keys.isEmpty(), fieldId + " must declare at least one option key");
      for (String locale : catalog.supportedLocales()) {
        Set<String> labels = new HashSet<String>();
        for (String key : keys) {
          assertTrue(
              catalog.contains(locale, key),
              locale + " is missing direct option localization key: " + key);
          String label = catalog.resolve(locale, key).text().trim();
          assertFalse(label.isEmpty(), locale + " has blank option label: " + key);
          assertFalse(label.contains(","), locale + " option label must not contain comma: " + key);
          assertTrue(
              labels.add(label),
              fieldId + " has duplicate option label in " + locale + ": " + label);
        }
      }
    }
  }

  @Test
  void canonicalizesLabelsSavedUnderThirdLanguageAndKeepsUnknownValues() {
    UiLocalizationCatalog catalog =
        UiLocalizationCatalog.builder()
            .add("en-US", "sxb.settings.option.theme.dark", UiMessage.simple("Dark", 64))
            .add("en-US", "sxb.settings.option.theme.light", UiMessage.simple("Light", 64))
            .add("ja-JP", "sxb.settings.option.theme.dark", UiMessage.simple("ダーク", 64))
            .add("ja-JP", "sxb.settings.option.theme.light", UiMessage.simple("ライト", 64))
            .build();

    assertEquals("dark", LunaSettingsChoiceLabelsV1.canonicalize(catalog, "sxb_themeMode", "ダーク"));
    assertEquals("light", LunaSettingsChoiceLabelsV1.canonicalize(catalog, "sxb_themeMode", "ライト"));
    assertEquals(
        "light", LunaSettingsChoiceLabelsV1.canonicalize(catalog, "sxb_themeMode", "Light"));
    assertEquals(
        "future-theme",
        LunaSettingsChoiceLabelsV1.canonicalize(catalog, "sxb_themeMode", "future-theme"));
  }
}
