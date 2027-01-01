/*
 * 职责：提供观景台等页面共用的二进制开关控件，完整处理指针、键盘、禁用和焦点态。
 * 数据流：调用方提供当前开关状态与切换回调；控件在本地维护过渡按压/悬停，激活时只回调一次。
 * 不变量：禁用节点不响应输入；按压后只有仍在控件内的释放才切换；空格/回车与点击语义一致。
 * 边界：不读取业务状态、不本地化标签；标签文字由父视图按行布局，开关只负责轨道、滑块和命中。
 * 失败语义：空动作立即拒绝；越界尺寸由布局夹紧，不因窄宽产生负半径或反向滑块。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 无文字标签的保留式二进制开关；父行负责标签与数值说明。 */
final class UiToggleSwitchV1 extends UiNode {
  private final Runnable onToggle;
  private boolean on;
  private boolean enabled;
  private boolean pressed;
  private boolean hovered;

  UiToggleSwitchV1(boolean initiallyOn, boolean enabled, Runnable onToggle) {
    super(UiStyle.fixed(42, 24));
    this.on = initiallyOn;
    this.enabled = enabled;
    this.onToggle = Objects.requireNonNull(onToggle, "onToggle");
  }

  boolean isOn() {
    return on;
  }

  /** 程序化同步外部状态；不触发玩家切换回调。 */
  void setOn(boolean value) {
    if (on == value) {
      return;
    }
    on = value;
    invalidate(bounds());
  }

  boolean isEnabled() {
    return enabled;
  }

  void setEnabled(boolean value) {
    if (enabled == value) {
      return;
    }
    enabled = value;
    if (!enabled) {
      pressed = false;
      hovered = false;
    }
    invalidate(bounds());
  }

  boolean isPressed() {
    return pressed;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, 42, 24);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    UiRect track =
        UiRect.of(
            bounds().x() + 1f,
            bounds().y() + (bounds().height() - 18f) * 0.5f,
            Math.max(20f, bounds().width() - 2f),
            18f);
    float radius = track.height() * 0.5f;
    int trackColor = on ? colors.focus() : colors.rail();
    float trackAlpha = enabled ? (on ? (hovered ? 1f : 0.94f) : (hovered ? 0.96f : 0.86f)) : 0.42f;
    // 开关轨道采用紧凑装甲倒角而不是外描边胶囊；禁用态降低面层透明度但仍保持结构轮廓，
    // 圆形滑块是唯一保留的真实圆形语义控件。
    float large = UiRoundedGlassPaintV1.armorLargeCut(track, radius);
    float small = UiRoundedGlassPaintV1.armorSmallCut(large);
    UiRoundedGlassPaintV1.fillArmorControl(
        context,
        track,
        large,
        small,
        large,
        small,
        trackColor,
        trackAlpha,
        on && enabled ? colors.focus() : colors.border(),
        enabled ? 0.24f : 0f);
    float knobRadius = Math.max(4f, track.height() * 0.5f - 2.2f);
    float centerX = on ? track.right() - radius : track.x() + radius;
    float centerY = track.y() + track.height() * 0.5f;
    int knobColor = enabled ? colors.surface() : colors.surfaceAlternate();
    UiRoundedGlassPaintV1.fillCircle(
        context, centerX, centerY, knobRadius, knobColor, enabled ? 1f : 0.78f);
    UiRoundedGlassPaintV1.outlineCircle(
        context,
        centerX,
        centerY,
        knobRadius,
        on && enabled ? colors.focus() : colors.border(),
        enabled ? 0.54f : 0.28f,
        1f);
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      boolean nextHovered = enabled && bounds().contains(event.x(), event.y());
      if (hovered != nextHovered) {
        hovered = nextHovered;
        invalidate(bounds());
      }
      // 开关是“按下再抬起”的点击语义，不能在释放帧的鼠标移动中因为物理键已松就清掉
      // pressed：宿主常先投递 primaryButtonDown=false 的 POINTER_MOVE，再投递 POINTER_UP。
      // 若提前清状态，后续抬起不会切换，玩家只能靠已聚焦后的空格键触发；移出范围仍由
      // onPointerExit 明确取消，丢失抬起则由 UiRoot 捕获取消兜底。
      return false;
    }
    if (!enabled) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && bounds().contains(event.x(), event.y())) {
      pressed = true;
      hovered = true;
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressed) {
      boolean activate = bounds().contains(event.x(), event.y());
      pressed = false;
      if (activate) {
        toggle();
      } else {
        invalidate(bounds());
      }
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN
        && (event.keyCode() == UiInputEventV1.KEY_ENTER
            || event.keyCode() == UiInputEventV1.KEY_SPACE)) {
      toggle();
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    hovered = false;
    pressed = false;
    invalidate(bounds());
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (!pressed) {
      return;
    }
    pressed = false;
    invalidate(bounds());
  }

  /** 返回当前按下动作是否会在该释放点真正切换；供数据链观察器在 pointer-up 时判定完成动作。 */
  boolean activatesAt(float x, float y) {
    return enabled && pressed && bounds().contains(x, y);
  }

  private void toggle() {
    on = !on;
    invalidate(bounds());
    onToggle.run();
  }
}
