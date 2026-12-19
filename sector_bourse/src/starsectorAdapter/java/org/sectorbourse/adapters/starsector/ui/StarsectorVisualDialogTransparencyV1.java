/*
 * 职责：通过 Starsector 公开 API 降低交互对话框背景压暗，并保持自定义面板绘制与输入链完整。
 * 边界：禁止反射、私有字段扫描和游戏类补丁；脚本沙箱拒绝的能力不得进入 UI 生命周期。
 * 失败语义：输入为空时返回 false；公开 API 调用异常由调用方保留自定义工作站，不得降级为不可交互界面。
 * 线程/生命周期：只在战役 UI 主线程、对话框创建后调用；不持有对象引用。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;

/** Starsector 原生对话框的公开 API 透明壳层适配。 */
final class StarsectorVisualDialogTransparencyV1 {
  private StarsectorVisualDialogTransparencyV1() {}

  /**
   * 清除父级 InteractionDialog 的背景压暗。
   *
   * <p>自定义可视窗口仍需保留自身 fader 和输入处理；这里只修改公开背景 dim，不触碰引擎内部对象。
   *
   * @param dialog 当前交互对话框
   * @return 完成公开 API 配置时为 true
   */
  static boolean configureInteractionDialog(InteractionDialogAPI dialog) {
    if (dialog == null) {
      return false;
    }
    dialog.setBackgroundDimAmount(0f);
    return true;
  }

  /**
   * 保持自定义面板自身不透明度为完全不透明，由终端主题控制各区域背景。
   *
   * @param root 自定义面板根节点
   * @return 完成公开 API 配置时为 true
   */
  static boolean configureCustomVisual(CustomPanelAPI root) {
    if (root == null) {
      return false;
    }
    root.setOpacity(1f);
    return true;
  }
}
