/*
 * 职责：把不可变 UiAction 单向投递到宿主或应用命令边界。
 * 边界：分发器不执行布局、绘制、权限判定或领域状态修改。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 把不可变 Action 投递到宿主或应用边界。 */
@FunctionalInterface
public interface UiActionDispatcher {
  /** 投递单个 Action；业务校验和状态修改由宿主完成。 */
  void dispatch(UiAction<?> action);
}
