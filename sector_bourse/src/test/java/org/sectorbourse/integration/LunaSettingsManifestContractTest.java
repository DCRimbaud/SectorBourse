/*
 * 测试职责：验证 LunaSettings 动态注册、桥接字段与图标入口严格收敛到批准的玩家配置集合。
 * 失败不变量：桥接与注册必须精确一致，已移除字段、公司命名、说明块和非诊断性能页不得回流。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class LunaSettingsManifestContractTest {
  @Test
  void everyBridgeFieldHasALocalizedRuntimeRegistration() throws IOException {
    Path bridgePath =
        Paths.get(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsBridge.java");
    Path registrarPath =
        Paths.get(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsRegistrar.java");
    Path pluginPath =
        Paths.get(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String bridge = new String(Files.readAllBytes(bridgePath), StandardCharsets.UTF_8);
    String registrar = new String(Files.readAllBytes(registrarPath), StandardCharsets.UTF_8);
    String plugin = new String(Files.readAllBytes(pluginPath), StandardCharsets.UTF_8);
    Set<String> identifiers = identifiers(bridge);

    Set<String> expected =
        new TreeSet<String>(
            Arrays.asList(
                "sxb_abbreviateLargeAmounts",
                "sxb_defaultTimeInForce",
                "sxb_developerMode",
                "sxb_directionColorConvention",
                "sxb_initialWorkspace",
                "sxb_marginLongEnabled",
                "sxb_maximumLeverage",
                "sxb_marketDatasetRecordingEnabled",
                "sxb_playerFactionColorPreset",
                "sxb_primaryOrderQuantity",
                "sxb_reduceMotion",
                "sxb_secondaryOrderQuantity",
                "sxb_shortSellingEnabled",
                "sxb_showDiagnosticsWorkspace",
                "sxb_showEconomyPreview",
                "sxb_showParticipantAttribution",
                "sxb_stopLossPercent",
                "sxb_stopProtectionPercent",
                "sxb_themeMode",
                "sxb_uiLoggingDetailed",
                "sxb_uiLoggingEnabled",
                "sxb_walletDepositCredits",
                "sxb_walletWithdrawalCredits"));
    assertEquals(expected, identifiers);
    for (String fieldId : identifiers) {
      assertTrue(
          registrar.contains("\"" + fieldId + "\""),
          "LunaSettingsRegistrar does not register field: " + fieldId);
    }
    assertFalse(identifiers.contains("sxb_language"));
    assertTrue(identifiers.contains("sxb_directionColorConvention"));
    assertTrue(identifiers.contains("sxb_playerFactionColorPreset"));
    assertTrue(identifiers.contains("sxb_marginLongEnabled"));
    assertTrue(identifiers.contains("sxb_shortSellingEnabled"));
    assertTrue(identifiers.contains("sxb_developerMode"));
    assertTrue(identifiers.contains("sxb_themeMode"));
    assertTrue(identifiers.contains("sxb_marketDatasetRecordingEnabled"));
    assertTrue(registrar.contains("\"sxb.settings.tab.diagnostics\""));
    assertTrue(registrar.contains("\"sxb.settings.diagnostics.record_dataset.label\""));
    assertTrue(registrar.contains("Record training datasets"));
    assertTrue(registrar.contains("记录训练数据"));
    assertFalse(registrar.contains("Performance"));
    assertFalse(registrar.contains("性能"));
    for (String removed :
        Arrays.asList(
            "sxb_language",
            "sxb_visibleMarketLimit",
            "sxb_companyNamePlayerCivil",
            "sxb_companyNamePlayerResources",
            "sxb_companyNamePlayerIndustry",
            "sxb_companyNamePlayerMedicalResearch",
            "sxb_companyNamePlayerFrontier",
            "sxb_companyDisplayNameOverridesZh",
            "sxb_companyDisplayNameOverridesEn",
            "sxb_maximumCatchUpTicksPerFrame")) {
      assertFalse(
          identifiers.contains(removed), "bridge still exposes removed Luna field: " + removed);
      assertFalse(
          registrar.contains("\"" + removed + "\""),
          "registrar still exposes removed Luna field: " + removed);
    }
    assertFalse(registrar.contains("Company names"));
    assertFalse(registrar.contains("公司命名"));
    assertFalse(registrar.contains("New campaign only"));
    assertFalse(registrar.contains("仅新开局"));
    assertFalse(registrar.contains("sxb_header_performance"));
    assertFalse(registrar.contains("sxb_header_campaign_start"));
    assertFalse(registrar.contains("sxb_text_campaign_start"));
    assertFalse(registrar.contains("sxb_text_internal"));
    assertFalse(bridge.contains("\"companyNames\""));
    assertFalse(bridge.contains("\"language\""));
    assertFalse(bridge.contains("\"visibleMarketLimit\""));
    assertFalse(bridge.contains("\"maximumCatchUpTicksPerFrame\""));
    assertFalse(registrar.contains("sxb_showAsciiGlitchEffects"));
    assertFalse(identifiers.contains("sxb_executionDifficulty"));
    assertFalse(identifiers.contains("sxb_followExecutionDifficulty"));
    assertFalse(identifiers.contains("sxb_ticksPerDay"));
    assertFalse(identifiers.contains("sxb_bootstrapSharesOutstandingBillions"));
    assertFalse(identifiers.contains("sxb_testingEnabled"));
    assertTrue(plugin.contains("LunaSettingsRegistrar.register()"));
    assertFalse(registrar.contains("java.lang.reflect"));
    assertTrue(registrar.contains("LunaSettingsForeignEntryGuardV1.removeForeignEntries()"));
    assertTrue(registrar.contains("LunaSettingsForeignEntryGuardV1.removeObsoleteEntries("));
    assertTrue(registrar.contains("LunaSettings.SettingsCreator"));
    Path guardPath =
        Paths.get(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsForeignEntryGuardV1.java");
    String guard = new String(Files.readAllBytes(guardPath), StandardCharsets.UTF_8);
    assertTrue(guard.contains("LunaSettingsLoader.INSTANCE.getHasLoaded()"));
    assertTrue(guard.contains("LunaSettingsLoader.getSettingsData()"));
    assertFalse(guard.contains("java.lang.reflect"));
    assertFalse(bridge.contains("java.lang.reflect"));
    assertTrue(bridge.contains("LunaSettings.getBoolean"));
    assertFalse(
        Files.exists(Paths.get("mod/sector_bourse/data/config/LunaSettings.csv")),
        "static CSV would duplicate and override runtime localized registration");
  }

  @Test
  void lunaConfigUsesAnExistingPreloadedAbilityIcon() throws IOException {
    Path configPath = Paths.get("mod/sector_bourse/data/config/LunaSettingsConfig.json");
    String config = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);

    assertTrue(config.contains("\"sector_bourse\""));
    assertTrue(config.contains("graphics/icons/abilities/sector_bourse_trading.png"));
    assertTrue(
        Files.exists(
            Paths.get("mod/sector_bourse/graphics/icons/abilities/sector_bourse_trading.png")));
  }

  private static Set<String> identifiers(String source) {
    Set<String> result = new TreeSet<String>();
    Matcher matcher = Pattern.compile("\"(sxb_[A-Za-z0-9]+)\"").matcher(source);
    while (matcher.find()) {
      result.add(matcher.group(1));
    }
    return result;
  }
}
