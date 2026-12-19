/*
 * 职责：验证 LunaLib 可读选项标签会映射回稳定内部配置值。
 * 边界：不加载游戏或 LunaLib，只测试纯字符串适配。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LunaSettingsBridgeLocaleTest {
  @Test
  void chineseAndEnglishRadioLabelsMapToCanonicalValues() {
    assertEquals(
        "international",
        LunaSettingsBridge.canonicalTextValue("sxb_directionColorConvention", "国际模式"));
    assertEquals(
        "chinese",
        LunaSettingsBridge.canonicalTextValue("sxb_directionColorConvention", "Chinese"));
    assertEquals("auto", LunaSettingsBridge.canonicalTextValue("sxb_language", "自动"));
    assertEquals("zh-Hans", LunaSettingsBridge.canonicalTextValue("sxb_language", "简体中文"));
    assertEquals("instrument", LunaSettingsBridge.canonicalTextValue("sxb_initialWorkspace", "行情"));
    assertEquals("GTC", LunaSettingsBridge.canonicalTextValue("sxb_defaultTimeInForce", "撤单前有效"));
  }

  @Test
  void legacyCanonicalAndUnknownValuesRemainStable() {
    assertEquals(
        "international",
        LunaSettingsBridge.canonicalTextValue("sxb_directionColorConvention", "international"));
    assertEquals(
        "company_research",
        LunaSettingsBridge.canonicalTextValue("sxb_initialWorkspace", "company_research"));
    assertEquals(
        "future-value", LunaSettingsBridge.canonicalTextValue("sxb_unknown", "future-value"));
  }
}
