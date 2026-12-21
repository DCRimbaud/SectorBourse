/*
 * 职责：验证 UI 诊断日志的战役配额隔离、轮转、最近行上限，以及关闭或重置后的清理行为。
 * 边界：通过包内文件端口注入纯内存存储，不触发 Global、common 文件或真实存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class TerminalUiRuntimeLogLifecycleTest {
  @Test
  void campaignWriteBudgetIsSharedAcrossDialogsAndFreshForNextCampaign() {
    MemoryFiles files = new MemoryFiles();
    TerminalDisplaySettingsV1 settings = displaySettings(true, true);
    StarsectorCampaignDiagnosticsV1 firstCampaign =
        new StarsectorCampaignDiagnosticsV1(true, false);

    TerminalUiRuntimeLog firstDialog = new TerminalUiRuntimeLog(settings, firstCampaign, files, 1L);
    firstDialog.summary("blocked-first-dialog");
    firstDialog.flush();
    TerminalUiRuntimeLog secondDialog =
        new TerminalUiRuntimeLog(settings, firstCampaign, files, 1L);
    secondDialog.summary("blocked-second-dialog");
    secondDialog.flush();

    assertFalse(files.values.containsKey(TerminalUiRuntimeLog.LOG_PATH));
    assertEquals(0, files.writeCount);

    StarsectorCampaignDiagnosticsV1 nextCampaign = new StarsectorCampaignDiagnosticsV1(true, false);
    TerminalUiRuntimeLog nextDialog =
        new TerminalUiRuntimeLog(settings, nextCampaign, files, 1_024L);
    nextDialog.summary("fresh-campaign-line");
    nextDialog.flush();

    assertTrue(files.values.containsKey(TerminalUiRuntimeLog.LOG_PATH));
    assertTrue(files.values.get(TerminalUiRuntimeLog.LOG_PATH).contains("fresh-campaign-line"));
  }

  @Test
  void rotatesLargeLogAndBoundsRecentLinesUntilSessionBufferReset() {
    MemoryFiles files = new MemoryFiles();
    char[] oldChars = new char[TerminalUiRuntimeLog.MAX_CHARS - 5];
    Arrays.fill(oldChars, 'x');
    String previousFile = new String(oldChars);
    files.values.put(TerminalUiRuntimeLog.LOG_PATH, previousFile);
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, false);
    TerminalUiRuntimeLog log =
        new TerminalUiRuntimeLog(
            displaySettings(true, true),
            diagnostics,
            files,
            TerminalUiRuntimeLog.MAX_TOTAL_WRITE_CHARS);

    log.summary("rotation-line");
    log.flush();

    assertEquals(previousFile, files.values.get(TerminalUiRuntimeLog.BACKUP_PATH));
    String rotated = files.values.get(TerminalUiRuntimeLog.LOG_PATH);
    assertFalse(rotated.startsWith("xxxxx"));
    assertTrue(rotated.contains("rotation-line"));

    for (int index = 0; index < 90; index++) {
      log.summary("recent-" + index);
    }
    String recent = log.recentLines();
    assertEquals(80, newlineCount(recent));
    assertFalse(recent.contains("recent-0\n"));
    assertTrue(recent.contains("recent-89"));

    int writesBeforeReset = files.writeCount;
    log.resetSessionBuffer();
    assertEquals("", log.recentLines());
    log.flush();
    assertEquals(writesBeforeReset, files.writeCount);
  }

  @Test
  void closedCampaignRejectsLateTerminalLogWritesAndRecentLines() {
    MemoryFiles files = new MemoryFiles();
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    TerminalUiRuntimeLog log =
        new TerminalUiRuntimeLog(displaySettings(true, true), diagnostics, files, 4_096L);
    diagnostics.close();

    log.summary("late-line");
    log.detailed("late-detail");
    log.flush();

    assertEquals(0, files.writeCount);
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

  private static final class MemoryFiles implements TerminalUiRuntimeLog.FileAccessV1 {
    private final Map<String, String> values = new LinkedHashMap<String, String>();
    private int writeCount;

    @Override
    public boolean exists(String path) {
      return values.containsKey(path);
    }

    @Override
    public String read(String path) throws IOException {
      return values.get(path);
    }

    @Override
    public void write(String path, String value) throws IOException {
      values.put(path, value);
      writeCount++;
    }
  }
}
