/*
 * 职责：定义 retained 工作台浮层的固定 z 顺序和输入策略。
 * 边界：只描述层级，不持有业务状态或具体宿主窗口。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 工作台浮层类型及稳定层级。 */
public enum UiLayerKindV1 {
  /** 右侧上下文抽屉。 */
  DRAWER(20, false),

  /** 锚定到控件的短时小面板。 */
  POPOVER(30, false),

  /** 独占输入的阻塞弹窗。 */
  MODAL(40, true),

  /** 不抢焦点的短反馈。 */
  TOAST(50, false),

  /** 不接收输入、只解释悬停内容的提示层。 */
  TOOLTIP(60, false);

  private final int z;
  private final boolean modal;

  UiLayerKindV1(int z, boolean modal) {
    this.z = z;
    this.modal = modal;
  }

  public int z() {
    return z;
  }

  public boolean modal() {
    return modal;
  }
}
