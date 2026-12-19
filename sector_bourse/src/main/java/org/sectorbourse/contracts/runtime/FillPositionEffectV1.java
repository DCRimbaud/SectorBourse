/*
 * 职责：声明已提交成交对持仓方向的显式效果，供只读 UI 配对开平仓。
 * 边界：只做稳定名称映射，不计算盈亏、不推断未知成交，也不改变账本。
 * 失败语义：未知持久化名称返回空，调用方必须保留 UNKNOWN 或拒绝。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Optional;

/** 成交对持仓的显式方向效果。 */
public enum FillPositionEffectV1 {
  UNKNOWN(false),
  OPEN_LONG(true),
  CLOSE_LONG(true),
  OPEN_SHORT(true),
  CLOSE_SHORT(true);

  private final boolean paired;

  FillPositionEffectV1(boolean paired) {
    this.paired = paired;
  }

  public boolean paired() {
    return paired;
  }

  public String persistedName() {
    return name();
  }

  public static Optional<FillPositionEffectV1> fromPersistedName(String value) {
    if (value == null) {
      return Optional.empty();
    }
    for (FillPositionEffectV1 effect : values()) {
      if (effect.name().equals(value)) {
        return Optional.of(effect);
      }
    }
    return Optional.empty();
  }
}
