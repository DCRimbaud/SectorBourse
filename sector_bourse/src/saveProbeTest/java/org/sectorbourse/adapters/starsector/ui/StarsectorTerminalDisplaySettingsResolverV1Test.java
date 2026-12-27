/*
 * 测试职责：验证 ABI84 typed 结果中的玩家势力预设色进入 Java 显示设置。
 * 失败诊断：若失败，先核对 flatbuffer 字段映射、预设枚举解析和默认值。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import sxb.protocol.SxbOp084ResolveTerminalDisplaySettingsResultV1T;
import sxb.protocol.SxbTerminalDisplaySettingsInputV1T;
import sxb.protocol.SxbTerminalDisplaySettingsPolicySettingsResultV1T;

class StarsectorTerminalDisplaySettingsResolverV1Test {
  @Test
  void typedDisplayResultCarriesPlayerFactionColorPreset() {
    SxbOp084ResolveTerminalDisplaySettingsResultV1T response = response("CYAN");

    StarsectorTerminalDisplaySettingsResolverV1.ResolutionV1 resolution =
        StarsectorTerminalDisplaySettingsResolverV1.validate(response);

    assertEquals(PlayerFactionColorPresetV1.CYAN, resolution.settings().playerFactionColorPreset());
  }

  @Test
  void unknownTypedPresetFailsClosed() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorTerminalDisplaySettingsResolverV1.validate(response("unknown")));
  }

  @Test
  void displaySettingsJsonMapsPresetIntoAbi84TypedInput() throws Exception {
    JSONObject source =
        new JSONObject("{\"playerFactionColorPreset\":\"cyan\",\"reduceMotion\":true}");

    SxbTerminalDisplaySettingsInputV1T typed =
        StarsectorCreditAmountDisplaySettings.toTyped(source);

    assertEquals("cyan", typed.getPlayerFactionColorPreset());
    assertTrue(typed.getHasReduceMotion());
    assertTrue(typed.getReduceMotion());
  }

  private static SxbOp084ResolveTerminalDisplaySettingsResultV1T response(String preset) {
    SxbTerminalDisplaySettingsPolicySettingsResultV1T settings =
        new SxbTerminalDisplaySettingsPolicySettingsResultV1T();
    settings.setAbbreviateLargeCreditAmounts(true);
    settings.setDirectionColorConvention("CHINESE");
    settings.setPlayerFactionColorPreset(preset);
    settings.setVisibleOrderLimit(5L);
    settings.setVisibleFillLimit(5L);
    settings.setVisibleMarketLimit(8L);
    settings.setVisibleIndustryLimit(16L);
    settings.setIndustryNamesPerMarketLimit(4L);
    settings.setShowEconomyPreview(true);
    settings.setShowParticipantAttribution(true);
    settings.setShowDiagnosticsWorkspace(true);
    settings.setInitialWorkspace("instrument");
    settings.setUiLoggingEnabled(true);
    settings.setUiLoggingDetailed(false);
    settings.setReduceMotion(false);
    SxbOp084ResolveTerminalDisplaySettingsResultV1T response =
        new SxbOp084ResolveTerminalDisplaySettingsResultV1T();
    response.setSettings(settings);
    response.setWarnings(new String[0]);
    return response;
  }
}
