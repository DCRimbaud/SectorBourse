/*
 * 职责：为各内容规格的领域色调提供统一的主题解析协议。
 * 数据流：领域 ToneV1 只映射到 UiSemanticToneV1，绘制阶段自动读取当前主题，不保存色值副本。
 * 不变量：所有实现共享同一方向色交换、对比度与主题生命周期，禁止各自 switch 颜色。
 * 边界：不拥有主题激活权，不解析本地化，也不缓存跨会话颜色。
 * 失败语义：未声明语义映射的实现无法通过统一门禁；空颜色集合立即拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 可解析到活动主题的 UI 色调。 */
public interface UiThemedToneV1 {
  /** 返回该领域色调对应的共享语义角色。 */
  UiSemanticToneV1 semanticTone();

  /** 使用当前活动主题解析颜色；调用发生在绘制阶段，因此不会冻结旧会话主题。 */
  default int argb() {
    return argb(UiTheme.defaults().colors());
  }

  /** 使用调用方已经解析完成的主题颜色，避免绘制热路径再次读取全局主题。 */
  default int argb(UiTheme.Colors colors) {
    Objects.requireNonNull(colors, "colors");
    return Objects.requireNonNull(semanticTone(), "semanticTone").argb(colors);
  }
}
