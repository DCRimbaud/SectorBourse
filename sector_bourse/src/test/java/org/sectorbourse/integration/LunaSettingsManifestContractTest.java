/*
 * 测试职责：验证 LunaSettings 动态注册、桥接字段和图标入口完整且可追踪。
 * 失败不变量：不得出现未注册字段、缺失映射或未加载的图标路径；测试开关必须显式注册。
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
                "sxb_companyNamePlayerCivil",
                "sxb_companyNamePlayerFrontier",
                "sxb_companyNamePlayerIndustry",
                "sxb_companyNamePlayerMedicalResearch",
                "sxb_companyNamePlayerResources",
                "sxb_companyDisplayNameOverridesEn",
                "sxb_companyDisplayNameOverridesZh",
                "sxb_defaultTimeInForce",
                "sxb_developerMode",
                "sxb_directionColorConvention",
                "sxb_initialWorkspace",
                "sxb_language",
                "sxb_marginLongEnabled",
                "sxb_maximumCatchUpTicksPerFrame",
                "sxb_maximumLeverage",
                "sxb_primaryOrderQuantity",
                "sxb_reduceMotion",
                "sxb_secondaryOrderQuantity",
                "sxb_shortSellingEnabled",
                "sxb_showEconomyPreview",
                "sxb_showParticipantAttribution",
                "sxb_stopLossPercent",
                "sxb_stopProtectionPercent",
                "sxb_visibleMarketLimit",
                "sxb_walletDepositCredits",
                "sxb_walletWithdrawalCredits"));
    assertEquals(expected, identifiers);
    for (String fieldId : identifiers) {
      assertTrue(
          registrar.contains("\"" + fieldId + "\""),
          "LunaSettingsRegistrar does not register field: " + fieldId);
    }
    assertTrue(identifiers.contains("sxb_language"));
    assertTrue(identifiers.contains("sxb_directionColorConvention"));
    assertTrue(identifiers.contains("sxb_marginLongEnabled"));
    assertTrue(identifiers.contains("sxb_shortSellingEnabled"));
    assertFalse(registrar.contains("sxb_showAsciiGlitchEffects"));
    assertFalse(identifiers.contains("sxb_executionDifficulty"));
    assertFalse(identifiers.contains("sxb_followExecutionDifficulty"));
    assertFalse(identifiers.contains("sxb_ticksPerDay"));
    assertFalse(identifiers.contains("sxb_bootstrapSharesOutstandingBillions"));
    assertFalse(identifiers.contains("sxb_uiLoggingEnabled"));
    assertFalse(identifiers.contains("sxb_testingEnabled"));
    assertTrue(plugin.contains("LunaSettingsRegistrar.register()"));
    assertFalse(registrar.contains("java.lang.reflect"));
    assertTrue(registrar.contains("LunaSettingsForeignEntryGuardV1.removeForeignEntries()"));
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
