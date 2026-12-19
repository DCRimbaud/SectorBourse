/*
 * 职责：封闭 Modal 内部按钮、输入框和快捷键均未认领的剩余输入。
 * 输入输出：读取 InputEventAPI 的 consumed 状态；未消费事件调用 consume，已消费事件保持原样。
 * 边界：只阻断输入，不读取坐标、按键、业务状态或组件树，也不替代输入框自身的文本处理。
 * 失败语义：null 和已消费事件返回 false，不重复 consume；合法 residual 事件返回 true。
 * 线程/生命周期：只在 Starsector UI 主线程的单次事件分发中调用。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.input.InputEventAPI;
import java.util.List;

/** Modal 子控件处理完成后的统一输入封闭边界。 */
final class ModalInputCaptureV1 {
  private ModalInputCaptureV1() {}

  /** 消费子控件没有认领的事件，避免穿透到 Campaign 或更下层组件。 */
  static boolean captureResidual(InputEventAPI event) {
    if (event == null || event.isConsumed()) {
      return false;
    }
    event.consume();
    return true;
  }

  /** 封闭这一帧剩余的未消费事件，供 Modal 提前结束事件循环后使用。 */
  static int captureResidual(List<InputEventAPI> events) {
    if (events == null || events.isEmpty()) {
      return 0;
    }
    int captured = 0;
    for (InputEventAPI event : events) {
      if (captureResidual(event)) {
        captured++;
      }
    }
    return captured;
  }
}
