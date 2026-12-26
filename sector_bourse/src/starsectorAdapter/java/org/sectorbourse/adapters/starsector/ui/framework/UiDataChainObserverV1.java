/*
 * 职责：接收 retained 根在真实绘制、命中和动作派发点观察到的数据链事实。
 * 边界：观察器只读节点绑定，不修改布局、控件状态或业务数据；incident 导出由宿主诊断边界负责。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Set;
import org.sectorbourse.ui.UiDataChainBindingV1;

/** UiRoot 与宿主机诊断之间的运行时数据链观察接口。 */
public interface UiDataChainObserverV1 {
  /** 缺少绑定、真实处理器不匹配或控件未登记时调用。 */
  void mismatch(String code, String detail);

  /** 每帧绘制后调用；paintedEntryIds 是本帧实际绘制的绑定条目。 */
  void onFrame(UiRoot root, long frameRevision, Set<String> paintedEntryIds);

  /** 稳态树没有待验证动作时允许跳过整树遍历，首次绘制和动作后仍必须观察。 */
  default boolean requiresFrameObservation() {
    return true;
  }

  /** 指针或键盘命中交互控件并准备激活时调用。 */
  void onAction(UiRoot root, UiNode node, UiDataChainBindingV1 binding);

  /** 命中路径发现交互节点无绑定时调用，避免只依赖绘制路径。 */
  default void onUnboundControl(UiRoot root, UiNode node, String path) {
    mismatch("CONTROL_WITHOUT_HANDLER", path + " " + node.getClass().getSimpleName());
  }
}
