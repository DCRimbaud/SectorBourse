/*
 * 职责：为共享页签提供稳定路由标识、本地化键与无资源目录时的英文回退文案。
 * 边界：只描述页签身份与标题，不保存选中态、业务数据或宿主资源解析结果。
 */
package org.sectorbourse.ui;

/** 可被共享页签注册表、Presenter 与输入路由共同消费的稳定页签描述。 */
public interface UiLocalizedTabV1 {
  /** 返回用于动作路由和状态恢复的稳定小写标识。 */
  String id();

  /** 返回必须在所有已声明 locale 中存在的稳定本地化键。 */
  String labelKey();

  /** 返回本地化目录不可用时仍可安全显示的英文短文案。 */
  String fallbackLabel();
}
