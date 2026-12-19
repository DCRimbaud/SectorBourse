/*
 * 职责：把游戏浮点观察值按 HALF_UP 口径转换为有界定点 long。
 * 边界：只处理有限 float 与正比例；NaN、无穷和 long 溢出返回空值，不创建逐值 BigDecimal。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.OptionalLong;

/** 经济观察共享的定点转换，保持 BigDecimal HALF_UP 的对称舍入语义。 */
final class ObservationFixedPointV1 {
  private ObservationFixedPointV1() {}

  static OptionalLong optionalFixed(float value, double scale) {
    if (!Float.isFinite(value) || !Double.isFinite(scale) || scale <= 0.0d) {
      return OptionalLong.empty();
    }
    double scaled = (double) value * scale;
    if (!Double.isFinite(scaled)) {
      return OptionalLong.empty();
    }
    double rounded = scaled < 0.0d ? -Math.floor(-scaled + 0.5d) : Math.floor(scaled + 0.5d);
    if (rounded > (double) Long.MAX_VALUE || rounded < (double) Long.MIN_VALUE) {
      return OptionalLong.empty();
    }
    return OptionalLong.of((long) rounded);
  }
}
