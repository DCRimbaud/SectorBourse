/*
 * 职责：集中定义 UI 语义色调及其到当前 UiTheme 的唯一解析规则。
 * 数据流：Content 声明语义角色，View 不携带固定色值，绘制时通过主题得到实际 ARGB。
 * 不变量：涨跌方向只由 POSITIVE/NEGATIVE 表示，禁止根据红绿通道猜测方向约定。
 * 边界：不读取业务状态、语言或存档；仅解析已激活的不可变主题 token。
 * 失败语义：空主题、空颜色集合或把非方向色调用于方向表面时立即拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 运行时、生产视图与预览共用的语义色调集合。 */
public enum UiSemanticToneV1 {
  TEXT,
  MUTED,
  ACCENT,
  INFO,
  POSITIVE,
  NEGATIVE,
  WARNING,
  SUCCESS,
  CRITICAL,
  MA5,
  MA10,
  MA20,
  WARM;

  /** 返回该语义在指定活动主题中的实际颜色；主题必须已完整解析。 */
  public int argb(UiTheme.Colors colors) {
    Objects.requireNonNull(colors, "colors");
    switch (this) {
      case MUTED:
        return colors.mutedText();
      case ACCENT:
        return colors.focus();
      case INFO:
        return colors.info();
      case POSITIVE:
        return colors.positive();
      case NEGATIVE:
        return colors.negative();
      case WARNING:
        return colors.warning();
      case SUCCESS:
        return colors.success();
      case CRITICAL:
        return colors.critical();
      case MA5:
        return colors.ma5();
      case MA10:
        return colors.ma10();
      case MA20:
        return colors.ma20();
      case WARM:
        return colors.warm();
      case TEXT:
      default:
        return colors.text();
    }
  }

  /** 只有 POSITIVE/NEGATIVE 可以驱动方向强度表面；其余角色拒绝进入该路径。 */
  public boolean isDirectional() {
    return this == POSITIVE || this == NEGATIVE;
  }

  /** 方向表面入口必须得到明确方向，防止把中性或强调色误当成涨跌编码。 */
  public UiSemanticToneV1 requireDirectional() {
    if (!isDirectional()) {
      throw new IllegalArgumentException("directional semantic tone required: " + name());
    }
    return this;
  }
}
