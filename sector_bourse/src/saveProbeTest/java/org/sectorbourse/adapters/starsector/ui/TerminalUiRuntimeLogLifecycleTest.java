/*
 * 测试职责：验证终端日志只写当前 Campaign 的有界内存窗口、不跨战役泄漏且关闭后拒绝迟到行。
 * 边界：纯内存构造，不访问 Global、SettingsAPI、common 文件或真实存档。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class TerminalUiRuntimeLogLifecycleTest {
  @Test
  void uiRecentLinesAreOwnedByOneCampaignAndFreshForNextCampaign() {
    StarsectorCampaignDiagnosticsV1 firstCampaign =
        new StarsectorCampaignDiagnosticsV1(true, false);
    StarsectorCampaignDiagnosticsV1 nextCampaign = new StarsectorCampaignDiagnosticsV1(true, false);
    TerminalUiRuntimeLog firstDialog =
        new TerminalUiRuntimeLog(displaySettings(true, true), firstCampaign);
    TerminalUiRuntimeLog secondDialog =
        new TerminalUiRuntimeLog(displaySettings(true, true), nextCampaign);

    firstDialog.summary("first-campaign-line");
    assertTrue(firstDialog.recentLines().contains("first-campaign-line"));
    assertFalse(secondDialog.recentLines().contains("first-campaign-line"));

    firstDialog.resetSessionBuffer();
    assertEquals("", firstDialog.recentLines());
    secondDialog.summary("next-campaign-line");
    assertTrue(secondDialog.recentLines().contains("next-campaign-line"));
  }

  @Test
  void recentLinesStayBoundedUntilSessionBufferReset() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, false);
    TerminalUiRuntimeLog log = new TerminalUiRuntimeLog(displaySettings(true, true), diagnostics);
    for (int index = 0; index < 90; index++) {
      log.summary("recent-" + index);
      if ((index & 1) == 0) {
        log.detailed("detail-" + index);
      }
    }
    String recent = log.recentLines();
    assertEquals(80, newlineCount(recent));
    assertFalse(recent.contains("recent-0\n"));
    assertTrue(recent.contains("recent-89"));
    log.resetSessionBuffer();
    assertEquals("", log.recentLines());
  }

  @Test
  void closedCampaignRejectsLateTerminalLogWritesAndRecentLines() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    TerminalUiRuntimeLog log = new TerminalUiRuntimeLog(displaySettings(true, true), diagnostics);
    diagnostics.close();

    log.summary("late-line");
    log.detailed("late-detail");
    log.flush();

    assertEquals("", log.recentLines());
  }

  private static TerminalDisplaySettingsV1 displaySettings(
      boolean loggingEnabled, boolean loggingDetailed) {
    return new TerminalDisplaySettingsV1(
        true,
        PriceDirectionColorConvention.CHINESE,
        TerminalDisplaySettingsV1.DEFAULT_VISIBLE_ORDER_LIMIT,
        TerminalDisplaySettingsV1.DEFAULT_VISIBLE_FILL_LIMIT,
        TerminalDisplaySettingsV1.DEFAULT_VISIBLE_MARKET_LIMIT,
        TerminalDisplaySettingsV1.DEFAULT_VISIBLE_INDUSTRY_LIMIT,
        TerminalDisplaySettingsV1.DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT,
        TerminalDisplaySettingsV1.DEFAULT_SHOW_ECONOMY_PREVIEW,
        TerminalDisplaySettingsV1.DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION,
        TerminalDisplaySettingsV1.DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE,
        WorkspaceId.INSTRUMENT,
        loggingEnabled,
        loggingDetailed,
        TerminalDisplaySettingsV1.DEFAULT_REDUCE_MOTION);
  }

  private static int newlineCount(String value) {
    int count = 0;
    for (int index = 0; index < value.length(); index++) {
      if (value.charAt(index) == '\n') {
        count++;
      }
    }
    return count;
  }
}
