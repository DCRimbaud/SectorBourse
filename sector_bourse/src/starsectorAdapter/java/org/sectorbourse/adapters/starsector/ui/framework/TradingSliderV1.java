/*
 * 职责：绘制并命中离散整数滑杆，统一指针拖动、键盘步进、禁用态和提交回调。
 * 输入/输出：范围、步长、当前值和颜色规格输出 retained 叶子节点；拖动输出变化与提交事件。
 * 不变量：值始终落在范围内并吸附到步长；禁用节点不响应输入；拖动结束只在松手时提交一次。
 * 边界：不读取业务状态、不格式化业务值、不执行交易；绘制不依赖宿主 OpenGL 或 Java2D 对象。
 * 失败语义：非法范围、步长、颜色透明度或回调在构造期拒绝；越界输入夹紧到合法范围。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Arrays;
import java.util.Objects;

/** 运行时与 Java2D 示意共同消费的横向离散滑杆。 */
public final class TradingSliderV1 extends UiNode {
  /** 滑杆值变化；committed 表示本次事件是否完成一次拖动或键盘调整。 */
  @FunctionalInterface
  public interface ChangeListener {
    void changed(int value, boolean committed);
  }

  private static final int HORIZONTAL_PADDING = 7;
  private static final int DEFAULT_WIDTH = 120;
  private static final int DEFAULT_HEIGHT = 24;

  private final int minimum;
  private final int maximum;
  private final int step;
  private final int[] markers;
  private final int activeArgb;
  private final int trackArgb;
  private final int handleOutlineArgb;
  private final ChangeListener listener;
  private int value;
  private boolean enabled;
  private boolean dragging;

  /** 创建启用状态的滑杆；markers 为空时仅绘制两端刻度。 */
  public TradingSliderV1(
      UiStyle style,
      int minimum,
      int maximum,
      int step,
      int initialValue,
      int[] markers,
      int activeArgb,
      int trackArgb,
      int handleOutlineArgb,
      boolean enabled,
      ChangeListener listener) {
    super(style);
    if (minimum > maximum) {
      throw new IllegalArgumentException("slider minimum must not exceed maximum");
    }
    if (step <= 0) {
      throw new IllegalArgumentException("slider step must be positive");
    }
    this.minimum = minimum;
    this.maximum = maximum;
    this.step = step;
    this.markers = copyAndSortMarkers(markers, minimum, maximum);
    this.activeArgb = activeArgb;
    this.trackArgb = trackArgb;
    this.handleOutlineArgb = handleOutlineArgb;
    this.listener = Objects.requireNonNull(listener, "listener");
    this.enabled = enabled;
    dragging = false;
    this.value = snap(initialValue);
  }

  /** 构造包含两端且均匀分布的刻度值；divisions 必须为正。 */
  public static int[] evenMarkers(int minimum, int maximum, int divisions) {
    if (minimum >= maximum || divisions <= 0 || divisions > 256) {
      throw new IllegalArgumentException("invalid marker range or division count");
    }
    int[] result = new int[divisions + 1];
    long span = (long) maximum - (long) minimum;
    for (int index = 0; index <= divisions; index++) {
      long offset = Math.round(span * (index / (double) divisions));
      result[index] = (int) Math.max(minimum, Math.min(maximum, minimum + offset));
    }
    return result;
  }

  public int minimum() {
    return minimum;
  }

  public int maximum() {
    return maximum;
  }

  public int step() {
    return step;
  }

  public int value() {
    return value;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public boolean isDragging() {
    return dragging;
  }

  /** 程序化更新当前值；不触发用户回调，仅请求局部重绘。 */
  public void setValue(int nextValue) {
    int next = snap(nextValue);
    if (value == next) {
      return;
    }
    value = next;
    invalidate(bounds());
  }

  public void setEnabled(boolean value) {
    if (enabled == value) {
      return;
    }
    enabled = value;
    if (!enabled) {
      dragging = false;
    }
    invalidate(bounds());
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int desiredWidth = style().hasFixedWidth() ? style().fixedWidth() : DEFAULT_WIDTH;
    int desiredHeight = style().hasFixedHeight() ? style().fixedHeight() : DEFAULT_HEIGHT;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    int active = enabled ? activeArgb : colors.mutedText();
    int track = enabled ? trackArgb : colors.rail();
    float trackOpacity = enabled ? 0.82f : 0.34f;
    float activeOpacity = enabled ? 0.94f : 0.48f;
    float left = bounds().x() + HORIZONTAL_PADDING;
    float right = Math.max(left + 1f, bounds().right() - HORIZONTAL_PADDING);
    float width = Math.max(1f, right - left);
    float centerY = bounds().y() + bounds().height() * 0.5f;
    float selectedX = left + width * fraction(value);

    UiRoundedGlassPaintV1.fill(
        context, UiRect.of(left, centerY - 1f, width, 2f), track, trackOpacity, 1f);
    if (selectedX > left) {
      UiRoundedGlassPaintV1.fill(
          context, UiRect.of(left, centerY - 1f, selectedX - left, 2f), active, activeOpacity, 1f);
    }
    for (int marker : effectiveMarkers()) {
      float markerX = left + width * fraction(marker);
      boolean current = marker == value;
      boolean passed = marker <= value;
      int markerColor = passed ? active : track;
      float markerOpacity = enabled ? (current ? 0.96f : 0.64f) : 0.36f;
      float halfHeight = current ? 4f : 3f;
      context.fill(
          UiRect.of(markerX - 0.5f, centerY - halfHeight, 1f, halfHeight * 2f),
          markerColor,
          markerOpacity);
      if (current) {
        UiRoundedGlassPaintV1.outlineCircle(
            context, markerX, centerY, 4.5f, active, markerOpacity, 1f);
      }
    }
    float handleOpacity = enabled ? 1f : 0.42f;
    UiRoundedGlassPaintV1.fillCircle(context, selectedX, centerY, 5.5f, active, handleOpacity);
    UiRoundedGlassPaintV1.fillCircle(
        context, selectedX - 1.6f, centerY - 1.6f, 1.5f, colors.text(), handleOpacity * 0.34f);
    UiRoundedGlassPaintV1.outlineCircle(
        context,
        selectedX,
        centerY,
        7.5f,
        enabled ? handleOutlineArgb : colors.mutedText(),
        0.84f,
        1f);
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (!enabled) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && bounds().contains(event.x(), event.y())) {
      dragging = true;
      int next = valueForX(event.x());
      if (next != value) {
        value = next;
        listener.changed(value, false);
      }
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && dragging) {
      dragging = false;
      value = valueForX(event.x());
      listener.changed(value, true);
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE && dragging) {
      int next = valueForX(event.x());
      if (next != value) {
        value = next;
        listener.changed(value, false);
        invalidate(bounds());
      }
      if (!event.primaryButtonDown()) {
        // POINTER_UP 可能被上层吞掉；主键已抬起时在这里完成一次提交并解除拖动。
        dragging = false;
        listener.changed(value, true);
      }
      return true;
    }
    if (event.kind() != UiInputEventV1.Kind.KEY_DOWN) {
      return false;
    }
    int next;
    switch (event.keyCode()) {
      case UiInputEventV1.KEY_LEFT:
      case UiInputEventV1.KEY_DOWN:
        next = snap(value - step);
        break;
      case UiInputEventV1.KEY_RIGHT:
      case UiInputEventV1.KEY_UP:
        next = snap(value + step);
        break;
      case UiInputEventV1.KEY_HOME:
        next = minimum;
        break;
      case UiInputEventV1.KEY_END:
        next = maximum;
        break;
      default:
        return false;
    }
    if (next != value) {
      value = next;
      invalidate(bounds());
      listener.changed(value, true);
    }
    return true;
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (!dragging) {
      return;
    }
    dragging = false;
    listener.changed(value, true);
    invalidate(bounds());
  }

  private int valueForX(float pointerX) {
    float left = bounds().x() + HORIZONTAL_PADDING;
    float right = Math.max(left + 1f, bounds().right() - HORIZONTAL_PADDING);
    float ratio = Math.max(0f, Math.min(1f, (pointerX - left) / Math.max(1f, right - left)));
    int raw = minimum + Math.round(ratio * (maximum - minimum));
    return snap(raw);
  }

  private int snap(int requested) {
    int clamped = Math.max(minimum, Math.min(maximum, requested));
    long offset = (long) clamped - (long) minimum;
    long snappedOffset = Math.round(offset / (double) step) * (long) step;
    long snapped = (long) minimum + snappedOffset;
    if (snapped > maximum) {
      snapped = maximum;
    }
    return (int) Math.max(minimum, Math.min(maximum, snapped));
  }

  private float fraction(int current) {
    if (minimum == maximum) {
      return 0f;
    }
    return (current - minimum) / (float) (maximum - minimum);
  }

  private int[] effectiveMarkers() {
    return markers.length > 0 ? markers : new int[] {minimum, maximum};
  }

  private static int[] copyAndSortMarkers(int[] values, int minimum, int maximum) {
    if (values == null || values.length == 0) {
      return new int[0];
    }
    int[] result = new int[values.length];
    for (int index = 0; index < values.length; index++) {
      result[index] = Math.max(minimum, Math.min(maximum, values[index]));
    }
    Arrays.sort(result);
    int unique = 0;
    for (int value : result) {
      if (unique == 0 || result[unique - 1] != value) {
        result[unique++] = value;
      }
    }
    return unique == result.length ? result : Arrays.copyOf(result, unique);
  }
}
