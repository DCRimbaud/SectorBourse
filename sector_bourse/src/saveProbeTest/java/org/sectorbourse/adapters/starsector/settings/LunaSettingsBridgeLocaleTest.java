/*
 * 职责：验证 LunaLib 可读选项标签会映射回稳定内部配置值。
 * 边界：不加载游戏或 LunaLib，只测试纯字符串适配。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.json.JSONObject;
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
    assertEquals("instrument", LunaSettingsBridge.canonicalTextValue("sxb_initialWorkspace", "行情"));
    assertEquals("GTC", LunaSettingsBridge.canonicalTextValue("sxb_defaultTimeInForce", "撤单前有效"));
    assertEquals(
        "amber", LunaSettingsBridge.canonicalTextValue("sxb_playerFactionColorPreset", "琥珀色"));
    assertEquals(
        "purple", LunaSettingsBridge.canonicalTextValue("sxb_playerFactionColorPreset", "Purple"));
  }

  @Test
  void legacyCanonicalAndUnknownValuesRemainStable() {
    assertEquals(
        "international",
        LunaSettingsBridge.canonicalTextValue("sxb_directionColorConvention", "international"));
    assertEquals(
        "company_research",
        LunaSettingsBridge.canonicalTextValue("sxb_initialWorkspace", "company_research"));
    assertEquals("简体中文", LunaSettingsBridge.canonicalTextValue("sxb_language", "简体中文"));
    assertEquals(
        "future-value", LunaSettingsBridge.canonicalTextValue("sxb_unknown", "future-value"));
  }

  @Test
  void bridgeOverlayWritesPlayerFactionColorPreset() throws Exception {
    JSONObject base =
        new JSONObject("{display:{playerFactionColorPreset:'purple',reduceMotion:false}}");
    JSONObject merged =
        LunaSettingsBridge.overlay(
            base,
            (key, type) ->
                "sxb_playerFactionColorPreset".equals(key)
                        && type == LunaSettingsBridge.ValueType.TEXT
                    ? Optional.of("green")
                    : Optional.empty());

    assertEquals("green", merged.getJSONObject("display").getString("playerFactionColorPreset"));
    assertEquals(false, merged.getJSONObject("display").getBoolean("reduceMotion"));
  }
}
