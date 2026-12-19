/*
 * 职责：验证独立数字输入对话框被引擎关闭时只通知一次父工作站恢复。
 * 边界：不加载 CustomPanel 或游戏会话；直接覆盖关闭回调幂等性。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PlayerNumericInputDialogLifecycleTest {
  @Test
  void duplicateDismissCallbacksNotifyParentOnlyOnce() {
    AtomicInteger dismissals = new AtomicInteger();
    PlayerNumericInputDialog dialog =
        new PlayerNumericInputDialog(
            420f,
            240f,
            "Credits",
            "Enter credits",
            "1000",
            "Confirm",
            "Cancel",
            "Invalid",
            value -> {
              // 生命周期测试不处理输入值。
            });
    dialog.setOnDismissed(dismissals::incrementAndGet);

    dialog.reportDismissed(0);
    dialog.reportDismissed(0);

    assertEquals(1, dismissals.get());
  }
}
