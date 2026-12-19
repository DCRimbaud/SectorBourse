/*
 * 职责：验证临时读取失败保留最后一次展示快照，同时始终报告过期只读状态。
 * 边界：不加载游戏、运行时或交易命令。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class RuntimeSnapshotDisplayPolicyV1Test {
  @Test
  void currentSnapshotWinsWhileReadsAreHealthy() {
    assertEquals(
        Optional.of("current"),
        RuntimeSnapshotDisplayPolicyV1.display(Optional.of("current"), Optional.of("last")));
    assertFalse(
        RuntimeSnapshotDisplayPolicyV1.isStale(Optional.of("current"), Optional.of("last")));
  }

  @Test
  void failedReadKeepsLastDisplayButMarksViewStale() {
    assertEquals(
        Optional.of("last"),
        RuntimeSnapshotDisplayPolicyV1.display(Optional.empty(), Optional.of("last")));
    assertTrue(RuntimeSnapshotDisplayPolicyV1.isStale(Optional.empty(), Optional.of("last")));
  }

  @Test
  void firstReadFailureHasNoStaleContentToShow() {
    assertEquals(
        Optional.empty(),
        RuntimeSnapshotDisplayPolicyV1.display(Optional.empty(), Optional.empty()));
    assertFalse(RuntimeSnapshotDisplayPolicyV1.isStale(Optional.empty(), Optional.empty()));
  }
}
