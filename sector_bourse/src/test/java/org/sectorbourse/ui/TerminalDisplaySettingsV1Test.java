/*
 * 职责：验证显示设置的默认值、范围以及隐藏诊断工作区的导航约束。
 * 失败诊断：优先检查边界值、初始工作区回退和开关组合。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class TerminalDisplaySettingsV1Test {
  @Test
  void defaultsExposeEveryWorkspaceAndOverview() {
    TerminalDisplaySettingsV1 settings = TerminalDisplaySettingsV1.defaults();

    assertTrue(settings.abbreviateLargeCreditAmounts());
    assertEquals(PriceDirectionColorConvention.CHINESE, settings.directionColorConvention());
    assertEquals(PlayerFactionColorPresetV1.PURPLE, settings.playerFactionColorPreset());
    assertEquals(5, settings.visibleOrderLimit());
    assertEquals(5, settings.visibleFillLimit());
    assertEquals(8, settings.visibleMarketLimit());
    assertEquals(16, settings.visibleIndustryLimit());
    assertEquals(4, settings.industryNamesPerMarketLimit());
    assertTrue(settings.showEconomyPreview());
    assertTrue(settings.showParticipantAttribution());
    assertTrue(settings.showDiagnosticsWorkspace());
    assertEquals(WorkspaceId.INSTRUMENT, settings.initialWorkspace());
    assertTrue(settings.uiLoggingEnabled());
    assertFalse(settings.uiLoggingDetailed());
    assertFalse(settings.developerMode());
    assertFalse(settings.reduceMotion());
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      assertTrue(settings.canNavigateTo(workspace));
    }
  }

  @Test
  void hiddenDiagnosticsCannotBeInitialOrNavigable() {
    TerminalDisplaySettingsV1 settings =
        new TerminalDisplaySettingsV1(
            false,
            PriceDirectionColorConvention.CHINESE,
            10,
            12,
            6,
            20,
            3,
            false,
            true,
            false,
            WorkspaceId.MARKETS,
            true,
            false,
            false);

    assertFalse(settings.canNavigateTo(WorkspaceId.DIAGNOSTICS));
    assertTrue(settings.canNavigateTo(WorkspaceId.MARKETS));
    assertFalse(settings.reduceMotion());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminalDisplaySettingsV1(
                true,
                PriceDirectionColorConvention.AUTO,
                5,
                5,
                8,
                16,
                4,
                true,
                true,
                false,
                WorkspaceId.DIAGNOSTICS,
                true,
                false,
                true));
  }

  @Test
  void everyDisplayRowLimitRejectsValuesOutsideItsContract() {
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(0, 5, 8, 16, 4));
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(5, 101, 8, 16, 4));
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(5, 5, 0, 16, 4));
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(5, 5, 65, 16, 4));
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(5, 5, 8, 129, 4));
    assertThrows(IllegalArgumentException.class, () -> settingsWithLimits(5, 5, 8, 16, 33));
  }

  @Test
  void explicitPlayerPresetIsRetained() {
    TerminalDisplaySettingsV1 settings =
        new TerminalDisplaySettingsV1(
            true,
            PriceDirectionColorConvention.INTERNATIONAL,
            5,
            5,
            8,
            16,
            4,
            true,
            true,
            true,
            WorkspaceId.INSTRUMENT,
            true,
            false,
            false,
            PlayerFactionColorPresetV1.CYAN);

    assertEquals(PlayerFactionColorPresetV1.CYAN, settings.playerFactionColorPreset());
  }

  @Test
  void stableWorkspaceIdsResolveCaseInsensitivelyAndRejectUnknownValues() {
    assertEquals(WorkspaceId.COMPANY_RESEARCH, WorkspaceId.fromId(" COMPANY_RESEARCH ").get());
    assertFalse(WorkspaceId.fromId("not-a-workspace").isPresent());
    assertEquals(WorkspaceId.ORDERS, NavigationState.initial(WorkspaceId.ORDERS).current());
    assertEquals(WorkspaceId.INSTRUMENT, settingsWithLimits(5, 5, 8, 16, 4).initialWorkspace());
  }

  private static TerminalDisplaySettingsV1 settingsWithLimits(
      int orders, int fills, int markets, int industries, int industryNamesPerMarket) {
    return new TerminalDisplaySettingsV1(
        true,
        PriceDirectionColorConvention.AUTO,
        orders,
        fills,
        markets,
        industries,
        industryNamesPerMarket,
        true,
        true,
        true,
        WorkspaceId.OVERVIEW,
        true,
        false,
        false);
  }
}
