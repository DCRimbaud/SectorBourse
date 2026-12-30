/*
 * 测试职责：验证运行时导航为每个 WorkspaceId 解析唯一本地化键，重点锁定 PORTHOLE 入口。
 * 失败诊断：若新增工作区后标题栏构造失败，先检查 workspaceLabel 的穷尽 switch 是否同步。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import org.sectorbourse.ui.WorkspaceId;

class TradingTerminalSessionPresenterWorkspaceLabelV1Test {
  @BeforeAll
  static void bindOfflineChartProjection() {
    // 运行时会话在字段初始化阶段创建图表视口；saveProbe 需安装离线运输实现，避免把测试宿主差异
    // 误判成导航文案失败。
    PriceChartProjectionPreviewTransportV1.bind();
  }

  @Test
  void everyWorkspaceResolvesThroughRuntimeNavigationLabeling() {
    LabelProbe probe = new LabelProbe();
    for (WorkspaceId workspace : WorkspaceId.values()) {
      WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
      String label = probe.workspaceLabel(workspace);
      assertEquals(canonical.labelKey(), probe.lastKey, workspace.name());
      assertFalse(label.trim().isEmpty(), workspace.name());
    }
    assertEquals("Porthole", probe.workspaceNavigationLabel(WorkspaceId.PORTHOLE));
  }

  /** 仅提供标签解析所需的最小 presenter 表面；不接触游戏对象、账本或会话快照。 */
  private static final class LabelProbe extends TradingTerminalSessionPresenterV1 {
    private String lastKey = "";

    @Override
    String signedPercent(long ppm) {
      return Long.toString(ppm);
    }

    @Override
    String label(String key, String fallback) {
      lastKey = key;
      return fallback;
    }

    @Override
    String instrumentDisplayName(String instrumentId) {
      return instrumentId;
    }

    @Override
    int companyNameColor(String instrumentId) {
      return 0;
    }
  }
}
