/*
 * 职责：把 Starsector 单帧输入批按原顺序逐条映射到 retained UiRoot，并仅消费已处理事件。
 * 输入/输出：InputEventAPI 列表与区域 PositionAPI 输出标准化输入分发；后续事件不会被前一条已处理事件截断。
 * 不变量：已消费事件不再读取坐标；同一批中的按下、移动、抬起按原顺序完整交付；坐标统一为宿主左上原点。
 * 边界：不持有捕获、不轮询物理键鼠、不解释业务动作，也不创建第二套输入队列。
 * 失败语义：空根或空宿主拒绝分发；单条未映射事件保持未消费，由更外层宿主继续判断。
 * 最近修改：2026-12-18。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;

/** 子面板事件批分发器；不因某条事件已处理而丢弃同批后续输入。 */
final class StarsectorUiInputDispatchV1 {
  private StarsectorUiInputDispatchV1() {}

  /** 逐条分发整批事件；处理成功的事件立即标记为已消费。 */
  static void dispatchAll(UiRoot root, PositionAPI host, List<InputEventAPI> events) {
    dispatchAll(root, host, events, 1f);
  }

  /** 按统一逻辑缩放系数逐条分发整批事件。 */
  static void dispatchAll(
      UiRoot root, PositionAPI host, List<InputEventAPI> events, float contentScale) {
    if (root == null || host == null || events == null || events.isEmpty()) {
      return;
    }
    for (InputEventAPI event : events) {
      if (dispatchOne(root, host, event, contentScale)) {
        event.consume();
      }
    }
  }

  /** 映射并分发一条事件；空事件或已消费事件在读坐标前跳过。 */
  static boolean dispatchOne(UiRoot root, PositionAPI host, InputEventAPI event) {
    return dispatchOne(root, host, event, 1f);
  }

  static boolean dispatchOne(
      UiRoot root, PositionAPI host, InputEventAPI event, float contentScale) {
    if (root == null || host == null || event == null || event.isConsumed()) {
      return false;
    }
    UiInputEventV1 normalized = normalize(event, host, contentScale);
    return normalized != null && root.dispatchInput(normalized);
  }

  /** 把宿主按键/鼠标事件统一映射为宿主局部坐标下的 retained 输入。 */
  static UiInputEventV1 normalize(InputEventAPI event, PositionAPI host) {
    return normalize(event, host, 1f);
  }

  static UiInputEventV1 normalize(InputEventAPI event, PositionAPI host, float contentScale) {
    if (event == null || host == null) {
      return null;
    }
    if (event.isLMBDownEvent()) {
      return StarsectorUiInputMapperV1.pointerDown(event, host, contentScale);
    }
    if (event.isLMBUpEvent()) {
      return StarsectorUiInputMapperV1.pointerUp(event, host, contentScale);
    }
    if (event.isMouseMoveEvent()) {
      return StarsectorUiInputMapperV1.pointerMove(event, host, contentScale);
    }
    if (event.isMouseScrollEvent()) {
      return StarsectorUiInputMapperV1.wheel(event, host, contentScale);
    }
    if (event.isKeyDownEvent() || event.isKeyUpEvent() || event.isRepeat()) {
      return StarsectorUiInputMapperV1.key(event);
    }
    return null;
  }
}
