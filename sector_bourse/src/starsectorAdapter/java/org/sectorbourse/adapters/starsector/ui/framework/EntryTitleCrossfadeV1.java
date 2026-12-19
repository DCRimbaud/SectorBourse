/*
 * 职责：用单个标量进度驱动终端入场标题与主界面的对称交叉过渡。
 * 输入/输出：帧时间推进或立即完成，输出标题 alpha、主界面 alpha 与活动状态。
 * 不变量：时长固定 520ms、使用 EASE_IN_OUT_CUBIC；任一时刻 titleAlpha + mainAlpha = 1。
 * 边界：不持有页面树、不读取市场或 Campaign 状态，不触发重建、测量或布局。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 入场标题与主工作台共享的唯一过渡进度。 */
public final class EntryTitleCrossfadeV1 {
  /** 入场交叉过渡时长，位于设计的 450-600ms 区间内。 */
  public static final float DURATION_SECONDS = 0.52f;

  private final UiAnimatedFloat progress;

  /** 创建入场进度；减少动态效果时直接处于完成态。 */
  public EntryTitleCrossfadeV1(boolean reducedMotion) {
    progress =
        new UiAnimatedFloat(
            reducedMotion ? 1f : 0f,
            reducedMotion ? 0f : DURATION_SECONDS,
            UiEasing.EASE_IN_OUT_CUBIC);
    if (!reducedMotion) {
      progress.animateTo(1f);
    }
  }

  /** 推进真实帧时间；返回本帧进度是否变化。 */
  public boolean advance(float deltaSeconds) {
    return progress.advance(deltaSeconds);
  }

  /** 立即完成入场；返回本次调用是否确实跳过了未完成的过渡。 */
  public boolean complete() {
    if (!progress.isAnimating()) {
      return false;
    }
    progress.snapTo(1f);
    return true;
  }

  /** 是否仍在入场过渡中。 */
  public boolean isActive() {
    return progress.isAnimating();
  }

  /** 当前经过三次缓动后的统一进度。 */
  public float progress() {
    return progress.value();
  }

  /** 主界面淡入 alpha；与标题共用同一标量。 */
  public float mainAlpha() {
    return progress.value();
  }

  /** 中心标题淡出 alpha；与主界面 alpha 之和恒为 1。 */
  public float titleAlpha() {
    return 1f - progress.value();
  }
}
