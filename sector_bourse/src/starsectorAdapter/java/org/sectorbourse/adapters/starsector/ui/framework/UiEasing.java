/*
 * 职责：提供确定性的 0..1 基础缓动函数。
 * 边界：纯数学函数，不读取时间、不触发失效、不持有 UI 状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 组件动画共享的缓动函数。 */
public enum UiEasing {
  /** 线性插值。 */
  LINEAR {
    @Override
    public float apply(float progress) {
      return progress;
    }
  },
  /** 先快后慢的三次缓出。 */
  EASE_OUT_CUBIC {
    @Override
    public float apply(float progress) {
      float inverse = 1f - progress;
      return 1f - inverse * inverse * inverse;
    }
  },
  /** 两端平滑的三次缓入缓出。 */
  EASE_IN_OUT_CUBIC {
    @Override
    public float apply(float progress) {
      return progress < 0.5f
          ? 4f * progress * progress * progress
          : 1f - (float) Math.pow(-2f * progress + 2f, 3f) / 2f;
    }
  };

  /** 将输入进度裁剪到 [0, 1] 后应用缓动。 */
  public abstract float apply(float progress);

  /** 统一裁剪动画进度，避免调用方产生越界值。 */
  public static float clampProgress(float progress) {
    if (Float.isNaN(progress)) {
      throw new IllegalArgumentException("progress must not be NaN");
    }
    return Math.max(0f, Math.min(1f, progress));
  }
}
