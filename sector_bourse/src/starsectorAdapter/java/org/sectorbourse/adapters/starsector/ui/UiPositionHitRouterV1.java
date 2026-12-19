/*
 * 职责：按 Base/Popover/Modal 层保存固定控件的真实 PositionAPI，并把顶层左键命中分发给动作。
 * 输入输出：注册 owner、PositionAPI、动作身份和 enabled；命中时消费 InputEventAPI 并输出动作。
 * 边界：不布局、不绘制、不读取业务状态，也不处理滚动区域中会随视口移动的临时坐标。
 * 失败语义：null 参数立即拒绝；已消费事件和非左键事件保持未处理，disabled 目标只阻断下层。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** 固定控件与同根 Modal/Popover 共用的引擎坐标命中路由。 */
public final class UiPositionHitRouterV1 {
  /** 固定控件的输入层；数值越大越优先。 */
  public enum LayerV1 {
    BASE,
    POPOVER,
    MODAL
  }

  private final Map<LayerV1, List<HitTargetV1>> targets =
      new EnumMap<LayerV1, List<HitTargetV1>>(LayerV1.class);

  public UiPositionHitRouterV1() {
    for (LayerV1 layer : LayerV1.values()) {
      targets.put(layer, new ArrayList<HitTargetV1>());
    }
  }

  /** 注册一个真实引擎命中区；同层后添加的目标优先。 */
  public void register(
      LayerV1 layer, Object owner, PositionAPI position, Object actionId, boolean enabled) {
    Objects.requireNonNull(layer, "layer");
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(position, "position");
    Objects.requireNonNull(actionId, "actionId");
    targets.get(layer).add(new HitTargetV1(owner, position, actionId, enabled));
  }

  /** 清空单层目标。 */
  public void clear(LayerV1 layer) {
    targets.get(Objects.requireNonNull(layer, "layer")).clear();
  }

  /** 只清空指定 owner 在单层注册的目标，例如重建一个工作台区域。 */
  public void clearOwner(LayerV1 layer, Object owner) {
    Objects.requireNonNull(owner, "owner");
    List<HitTargetV1> layerTargets = targets.get(Objects.requireNonNull(layer, "layer"));
    layerTargets.removeIf(target -> target.owner().equals(owner));
  }

  /** 终端关闭时一次释放全部层和 PositionAPI 引用。 */
  public void clearAll() {
    for (List<HitTargetV1> layerTargets : targets.values()) {
      layerTargets.clear();
    }
  }

  /**
   * 只扫描当前活动层；命中后先消费事件，再执行 enabled 动作。
   *
   * <p>已消费事件不读取坐标或类型，避免 PatchLib/嵌套组件环境下访问失效 getter。
   */
  public boolean dispatchPointerDown(
      LayerV1 activeLayer, InputEventAPI event, Consumer<Object> actionSink) {
    Objects.requireNonNull(activeLayer, "activeLayer");
    Objects.requireNonNull(actionSink, "actionSink");
    if (event == null || event.isConsumed() || !event.isLMBDownEvent()) {
      return false;
    }
    List<HitTargetV1> layerTargets = targets.get(activeLayer);
    for (int index = layerTargets.size() - 1; index >= 0; index--) {
      HitTargetV1 target = layerTargets.get(index);
      if (!target.position().containsEvent(event)) {
        continue;
      }
      event.consume();
      if (target.enabled()) {
        actionSink.accept(target.actionId());
      }
      return true;
    }
    return false;
  }

  /** 当前层注册数量，仅供测试和诊断，不参与布局。 */
  public int size(LayerV1 layer) {
    return targets.get(Objects.requireNonNull(layer, "layer")).size();
  }

  /** 保留 owner 身份以支持区域级精确清理。 */
  private static final class HitTargetV1 {
    private final Object owner;
    private final PositionAPI position;
    private final Object actionId;
    private final boolean enabled;

    private HitTargetV1(Object owner, PositionAPI position, Object actionId, boolean enabled) {
      this.owner = owner;
      this.position = position;
      this.actionId = actionId;
      this.enabled = enabled;
    }

    private Object owner() {
      return owner;
    }

    private PositionAPI position() {
      return position;
    }

    private Object actionId() {
      return actionId;
    }

    private boolean enabled() {
      return enabled;
    }
  }
}
