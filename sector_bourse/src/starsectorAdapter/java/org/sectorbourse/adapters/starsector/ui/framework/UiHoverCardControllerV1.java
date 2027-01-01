/*
 * 职责：管理可停留悬停卡的显示延迟、两秒停留锁定、安全移动走廊、离开延迟和手动关闭。
 * 数据流：宿主传入锚点/卡片矩形与当前时间，控制器只输出 open/locked/progress 状态，不创建节点或读取业务数据。
 * 边界：同一控制器只对应一个活动锚点；悬停内容是否可交互、如何绘制进度由宿主组件消费状态完成。
 * 失败语义：非有限坐标或倒退时间不改变已提交状态，避免动画进度跳变和意外锁定。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/**
 * 悬停卡交互状态机。
 *
 * <p>设计依据：W3C WCAG 2.2 1.4.13 要求悬停内容可关闭、可悬停并持续可见；WAI-ARIA Tooltip
 * 模式要求包含可聚焦操作时使用非模态窗口。这里采用短延迟出现、连续停留两秒锁定、安全走廊和 离开缓冲，锁定后持续保留直到 ESC、点击关闭或页面切换。
 */
final class UiHoverCardControllerV1 {
  static final long SHOW_DELAY_NANOS = 450_000_000L;
  static final long LOCK_DELAY_NANOS = 2_000_000_000L;
  static final long CLOSE_DELAY_NANOS = 220_000_000L;
  private static final float CORRIDOR_PADDING = 14f;

  private long anchorEnteredAtNanos = Long.MIN_VALUE;
  private long hideStartedAtNanos = Long.MIN_VALUE;
  private boolean open;
  private boolean locked;
  private boolean suppressed;
  private boolean pointerInAnchor;
  private boolean pointerInCard;
  private boolean pointerInCorridor;
  private boolean anchorFocused;
  private long lastAcceptedNanos = Long.MIN_VALUE;

  /** 锚点获得指针或焦点时开始计时；锁定状态不会因新锚点事件自动丢失。 */
  void anchorEntered(long nowNanos) {
    if (!acceptTime(nowNanos) || locked || suppressed) {
      return;
    }
    // 单独通知锚点进入时也必须显式标记指针仍在锚点内；否则 advance 会立刻把刚写入的时间清掉，
    // 直到下一次 pointerMoved 才重新从零计时，导致短按和键盘焦点永远无法按约定延迟出现。
    pointerInAnchor = true;
    if (anchorEnteredAtNanos == Long.MIN_VALUE) {
      anchorEnteredAtNanos = nowNanos;
    }
    hideStartedAtNanos = Long.MIN_VALUE;
    advance(nowNanos);
  }

  /** 更新指针相对锚点、卡片及安全走廊的位置，驱动显示、锁定与离开关闭。 */
  void pointerMoved(float x, float y, UiRect anchorBounds, UiRect cardBounds, long nowNanos) {
    if (!Float.isFinite(x) || !Float.isFinite(y) || !acceptTime(nowNanos)) {
      return;
    }
    Objects.requireNonNull(anchorBounds, "anchorBounds");
    boolean insideAnchor = anchorBounds.contains(x, y);
    boolean insideCard =
        open && cardBounds != null && cardBounds.isPositive() && cardBounds.contains(x, y);
    if (suppressed && !insideAnchor && !anchorFocused) {
      suppressed = false;
    }
    pointerInAnchor = insideAnchor;
    pointerInCard = insideCard;
    pointerInCorridor =
        open
            && !insideAnchor
            && !insideCard
            && cardBounds != null
            && cardBounds.isPositive()
            && insideSafeCorridor(x, y, anchorBounds, cardBounds);
    if ((insideAnchor || insideCard || pointerInCorridor) && !suppressed) {
      hideStartedAtNanos = Long.MIN_VALUE;
      if (anchorEnteredAtNanos == Long.MIN_VALUE) {
        anchorEnteredAtNanos = nowNanos;
      }
    }
    advance(nowNanos);
  }

  /** 键盘焦点进入或离开锚点时使用与会话延迟相同的显示与收起规则。 */
  void focusChanged(boolean focused, long nowNanos) {
    if (!acceptTime(nowNanos)) {
      return;
    }
    anchorFocused = focused;
    if (focused && !suppressed && anchorEnteredAtNanos == Long.MIN_VALUE) {
      anchorEnteredAtNanos = nowNanos;
    }
    if (focused) {
      hideStartedAtNanos = Long.MIN_VALUE;
    }
    advance(nowNanos);
  }

  /** ESC 或明确关闭后禁止当前停留立即重开；指针/焦点真正离开锚点后恢复。 */
  void dismiss() {
    suppressed = true;
    open = false;
    locked = false;
    pointerInCard = false;
    pointerInCorridor = false;
    anchorEnteredAtNanos = Long.MIN_VALUE;
    hideStartedAtNanos = Long.MIN_VALUE;
  }

  /** 推进时间状态；宿主每帧只需传入同一单调时钟，不重复执行几何命中测试。 */
  boolean advance(long nowNanos) {
    if (!acceptTime(nowNanos)) {
      return false;
    }
    advanceAccepted(nowNanos);
    return true;
  }

  private void advanceAccepted(long nowNanos) {
    boolean active =
        !suppressed && (pointerInAnchor || pointerInCard || pointerInCorridor || anchorFocused);
    if (active) {
      hideStartedAtNanos = Long.MIN_VALUE;
      if (anchorEnteredAtNanos == Long.MIN_VALUE) {
        anchorEnteredAtNanos = nowNanos;
      }
      long elapsed = Math.max(0L, nowNanos - anchorEnteredAtNanos);
      if (!open && elapsed >= SHOW_DELAY_NANOS) {
        open = true;
      }
      if (open && !locked && elapsed >= LOCK_DELAY_NANOS) {
        locked = true;
      }
      return;
    }
    if (locked) {
      return;
    }
    if (open) {
      if (hideStartedAtNanos == Long.MIN_VALUE) {
        hideStartedAtNanos = nowNanos;
      }
      if (nowNanos - hideStartedAtNanos >= CLOSE_DELAY_NANOS) {
        open = false;
        anchorEnteredAtNanos = Long.MIN_VALUE;
        hideStartedAtNanos = Long.MIN_VALUE;
      }
    } else if (!suppressed) {
      anchorEnteredAtNanos = Long.MIN_VALUE;
      hideStartedAtNanos = Long.MIN_VALUE;
    }
  }

  boolean isOpen(long nowNanos) {
    if (!advance(nowNanos)) {
      return open;
    }
    return open;
  }

  boolean isLocked(long nowNanos) {
    if (!advance(nowNanos)) {
      return locked;
    }
    return locked;
  }

  /**
   * 返回 0..1 的锁环进度；从开始悬停计时，两秒时完整点亮。
   *
   * <p>进度由时间单调计算，不保存可漂移的累计增量；渲染层把该值映射到边框一圈高亮段。
   */
  float lockProgress(long nowNanos) {
    if (!advance(nowNanos)) {
      nowNanos = lastAcceptedNanos;
    }
    if (nowNanos == Long.MIN_VALUE) {
      return locked ? 1f : 0f;
    }
    if (locked) {
      return 1f;
    }
    if (!open || anchorEnteredAtNanos == Long.MIN_VALUE) {
      return 0f;
    }
    long elapsed = Math.max(0L, nowNanos - anchorEnteredAtNanos);
    return Math.max(0f, Math.min(1f, elapsed / (float) LOCK_DELAY_NANOS));
  }

  /**
   * 判断点是否位于锚点与卡片中心连线两侧的安全走廊内。
   *
   * <p>这条走廊只解决“从触发器移向已展开卡片”的中间空隙，不把整块背景都视为悬停区； 大鼠标指针或低精度指针可以沿走廊进入卡片继续阅读和操作。
   */
  static boolean insideSafeCorridor(float x, float y, UiRect anchorBounds, UiRect cardBounds) {
    if (anchorBounds == null || cardBounds == null) {
      return false;
    }
    if (anchorBounds.contains(x, y) || cardBounds.contains(x, y)) {
      return true;
    }
    UiRect anchor = expand(anchorBounds, CORRIDOR_PADDING);
    UiRect card = expand(cardBounds, CORRIDOR_PADDING);
    if (anchor.contains(x, y) || card.contains(x, y)) {
      return true;
    }
    // 两矩形之间使用凸包形的过渡安全带，而不是只检查中心连线两侧的窄胶囊：
    // 指针从锚点右缘水平移向卡片左缘时同样属于直线最短路径，不能因为两框高度不同被判为离开。
    if (anchor.right() <= card.x() || card.right() <= anchor.x()) {
      UiRect left = anchor.right() <= card.x() ? anchor : card;
      UiRect right = left == anchor ? card : anchor;
      if (x < left.right() || x > right.x() || right.x() - left.right() <= 0.001f) {
        return false;
      }
      float t = (x - left.right()) / (right.x() - left.right());
      float top = lerp(left.y(), right.y(), t);
      float bottom = lerp(left.bottom(), right.bottom(), t);
      return y >= top && y <= bottom;
    }
    if (anchor.bottom() <= card.y() || card.bottom() <= anchor.y()) {
      UiRect top = anchor.bottom() <= card.y() ? anchor : card;
      UiRect bottom = top == anchor ? card : anchor;
      if (y < top.bottom() || y > bottom.y() || bottom.y() - top.bottom() <= 0.001f) {
        return false;
      }
      float t = (y - top.bottom()) / (bottom.y() - top.bottom());
      float left = lerp(top.x(), bottom.x(), t);
      float right = lerp(top.right(), bottom.right(), t);
      return x >= left && x <= right;
    }
    return false;
  }

  private static UiRect expand(UiRect bounds, float padding) {
    return UiRect.of(
        bounds.x() - padding,
        bounds.y() - padding,
        bounds.width() + padding * 2f,
        bounds.height() + padding * 2f);
  }

  private static float lerp(float start, float end, float t) {
    return start + (end - start) * t;
  }

  private boolean acceptTime(long nowNanos) {
    if (!validTime(nowNanos)
        || (lastAcceptedNanos != Long.MIN_VALUE && nowNanos < lastAcceptedNanos)) {
      return false;
    }
    lastAcceptedNanos = nowNanos;
    return true;
  }

  private static boolean validTime(long nowNanos) {
    return nowNanos >= 0L;
  }
}
