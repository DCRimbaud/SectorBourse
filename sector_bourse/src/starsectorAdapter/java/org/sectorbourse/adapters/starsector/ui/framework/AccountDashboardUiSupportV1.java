/*
 * 职责：集中账户仪表盘各专用节点共用的卡片、文本布局、软色标签和进度条绘制规则。
 * 输入/输出：只接收当前渲染上下文与已解析内容，不持有业务状态。
 * 边界：不读取 Session、快照或本地化资源；所有颜色来自当前活动主题。
 * 失败语义：非法矩形或空文本在布局阶段安全退化，不抛异常中断整页绘制。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 账户专用卡片子视图共享的轻量绘制辅助。 */
final class AccountDashboardUiSupportV1 {
  private AccountDashboardUiSupportV1() {}

  /** 提前排版并在多帧间复用的单行文本。 */
  static final class PreparedText {
    private final String text;
    private final UiTextStyle style;
    private UiTextLayoutV1 layout = UiTextLayoutV1.empty();

    private PreparedText(String text, UiTextStyle style) {
      this.text = text == null ? "" : text;
      this.style = Objects.requireNonNull(style, "text style");
    }

    void layout(int width, UiTextMeasureContext context) {
      if (text.isEmpty()) {
        layout = UiTextLayoutV1.empty();
        return;
      }
      layout =
          UiTextLayoutEngineV1.layout(
              text,
              style,
              Math.max(1, width),
              context == null ? UiTextMeasureContext.FALLBACK : context);
    }

    void draw(
        UiRenderContext context,
        float x,
        float y,
        float width,
        float height,
        int color,
        float opacity) {
      if (layout.lines().isEmpty()) {
        return;
      }
      float cursorY = y + Math.max(0f, (height - layout.height()) * 0.5f);
      for (String line : layout.lines()) {
        context.drawText(
            line,
            UiRect.of(x, cursorY, Math.max(1f, width), layout.lineHeight()),
            style.fontKey(),
            color,
            opacity,
            style.alignment());
        cursorY += layout.lineStep();
      }
    }

    float measuredWidth() {
      return layout.width();
    }

    int lineHeight() {
      return layout.lineHeight();
    }
  }

  static PreparedText left(String text, String fontKey, int lineHeight) {
    return new PreparedText(
        text,
        UiTextStyle.singleLine(fontKey, lineHeight)
            .alignment(UiTextAlignment.LEFT)
            .ellipsize(true));
  }

  static PreparedText right(String text, String fontKey, int lineHeight) {
    return new PreparedText(
        text,
        UiTextStyle.singleLine(fontKey, lineHeight)
            .alignment(UiTextAlignment.RIGHT)
            .ellipsize(true));
  }

  static PreparedText center(String text, String fontKey, int lineHeight) {
    return new PreparedText(
        text,
        UiTextStyle.singleLine(fontKey, lineHeight)
            .alignment(UiTextAlignment.CENTER)
            .ellipsize(true));
  }

  static int panelSurface(UiTheme.Colors colors) {
    return TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.surfaceAlternate(), 0.48f);
  }

  static void paintPanel(UiRenderContext context, UiRect bounds, float radius, boolean emphasized) {
    if (bounds == null || !bounds.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    int fill = emphasized ? colors.surface() : panelSurface(colors);
    UiRoundedGlassPaintV1.fillPanel(context, bounds, fill, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(
        context,
        bounds,
        emphasized ? colors.focus() : colors.border(),
        emphasized ? 0.32f : 0.48f,
        1f,
        radius);
    // 所有账户/订单卡片共享一条克制的顶缘反射与底部收边，避免纯平色块在浅色主题下糊成一片；
    // 两条线都内缩在圆角安全带内，不改变面板命中，也不覆盖子控件或文字。
    float inset = Math.min(radius, bounds.width() * 0.25f);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(
            bounds.x() + inset, bounds.y() + 1f, Math.max(1f, bounds.width() - inset * 2f), 1f),
        colors.surface(),
        emphasized ? 0.72f : 0.54f,
        1f);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(
            bounds.x() + inset,
            bounds.bottom() - 1f,
            Math.max(1f, bounds.width() - inset * 2f),
            1f),
        colors.border(),
        emphasized ? 0.26f : 0.18f,
        1f);
  }

  /** 软底标签先铺表面再叠语义色，深色主题不会因白底混合出现刺眼浅块。 */
  static int softChipSurface(UiTheme.Colors colors, UiSemanticToneV1 tone) {
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "chip tone");
    if (checked.isDirectional()) {
      return colors.directionalSoftFill(checked);
    }
    int base =
        TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.surfaceAlternate(), 0.10f);
    return TradingWorkstationPaletteV1.mixRgb(base, checked.argb(colors), 0.14f);
  }

  static int toneText(UiTheme.Colors colors, UiSemanticToneV1 tone, int backgroundArgb) {
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "text tone");
    return checked.isDirectional()
        ? colors.directionalText(checked, backgroundArgb)
        : colors.readableText(checked.argb(colors), backgroundArgb);
  }

  /** 计算软底标签上的实际文字色，保证语义色在当前明暗表面上仍达到正文对比度。 */
  static int softChipText(UiTheme.Colors colors, UiSemanticToneV1 tone) {
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "chip tone");
    return toneText(colors, checked, softChipSurface(colors, checked));
  }

  static void paintSoftChip(
      UiRenderContext context, UiRect bounds, UiSemanticToneV1 tone, float radius) {
    if (bounds == null || !bounds.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "chip tone");
    int fill = softChipSurface(colors, checked);
    if (checked.isDirectional()) {
      UiRoundedGlassPaintV1.fill(context, bounds, fill, 1f, radius);
    } else {
      UiRoundedGlassPaintV1.fill(context, bounds, colors.surface(), 0.90f, radius);
      UiRoundedGlassPaintV1.fill(context, bounds, checked.argb(colors), 0.14f, radius);
    }
  }

  static void paintProgressTrack(
      UiRenderContext context, UiRect track, float fraction, int fillColor) {
    if (track == null || !track.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.max(1f, track.height() * 0.5f);
    UiRoundedGlassPaintV1.fill(context, track, colors.rail(), 1f, radius);
    float clamped = clamp(fraction, 0f, 1f);
    if (clamped <= 0f) {
      return;
    }
    float width = Math.max(track.height(), track.width() * clamped);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(track.x(), track.y(), Math.min(track.width(), width), track.height()),
        fillColor,
        0.96f,
        radius);
  }

  /**
   * 按语义角色绘制进度条，避免把文字方向色直接放大成高亮色块。
   *
   * <p>方向性色调读取 {@link UiTheme.Colors#directionalDataFill(UiSemanticToneV1)}， 因此仍跟随主题与 LunaLib
   * 涨跌交换；非方向性色调继续使用自身语义色。所有调用点 共用轨道、圆角和最小可见宽度规则，不在单个页面另调填充色。
   */
  static void paintSemanticProgressTrack(
      UiRenderContext context, UiRect track, float fraction, UiSemanticToneV1 tone) {
    if (context == null || track == null || !track.isPositive()) {
      return;
    }
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "progress tone");
    UiTheme.Colors colors = context.theme().colors();
    paintProgressTrack(context, track, fraction, semanticProgressFill(colors, checked));
  }

  /** 返回当前主题下进度条及其旋钮环共用的语义填充色，避免两者一明一暗。 */
  static int semanticProgressFill(UiTheme.Colors colors, UiSemanticToneV1 tone) {
    UiSemanticToneV1 checked = Objects.requireNonNull(tone, "progress tone");
    Objects.requireNonNull(colors, "colors");
    return checked.isDirectional() ? colors.directionalDataFill(checked) : checked.argb(colors);
  }

  static void paintSegmentedProgress(
      UiRenderContext context,
      UiRect track,
      List<AccountDashboardContentV1.ProgressSegmentV1> segments) {
    if (track == null || !track.isPositive() || segments == null || segments.isEmpty()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.max(1f, track.height() * 0.5f);
    UiRoundedGlassPaintV1.fill(context, track, colors.rail(), 1f, radius);
    float cursor = track.x();
    for (AccountDashboardContentV1.ProgressSegmentV1 segment : segments) {
      if (segment == null || segment.fraction() <= 0f || cursor >= track.right()) {
        continue;
      }
      float width = Math.max(2f, track.width() * segment.fraction());
      float available = Math.max(0f, track.right() - cursor);
      float painted = Math.min(available, width);
      if (painted > 0f) {
        UiRoundedGlassPaintV1.fill(
            context,
            UiRect.of(cursor, track.y(), painted, track.height()),
            segment.tone().argb(colors),
            0.96f,
            radius);
        cursor += painted;
      }
    }
  }

  static void hairline(UiRenderContext context, float x1, float y, float x2, boolean strong) {
    if (x2 <= x1) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    context.fill(UiRect.of(x1, y, x2 - x1, 1f), colors.border(), strong ? 0.70f : 0.34f);
  }

  /**
   * 沿水平基线绘制等距细刻度，用于进度条与时间线的轻量遥测装饰。
   *
   * <p>刻度只描述分段位置，不携带业务数值，也不参与命中；调用方给出首尾坐标、刻度和高度， 保证所有卡片使用同一密度，不在各页面单独手写装饰线。
   */
  static void paintTicks(
      UiRenderContext context,
      float x1,
      float y,
      float x2,
      int count,
      float height,
      int argb,
      float opacity) {
    if (x2 <= x1 || count < 2 || !(height > 0f) || !(opacity > 0f)) {
      return;
    }
    float span = x2 - x1;
    for (int index = 0; index < count; index++) {
      float x = x1 + span * index / (count - 1f);
      context.fill(UiRect.of(x, y, 1f, height), argb, opacity);
    }
  }

  static void sparkline(UiRenderContext context, List<Float> points, UiRect bounds, int color) {
    if (points == null || points.size() < 2 || bounds == null || !bounds.isPositive()) {
      return;
    }
    float minimum = Float.POSITIVE_INFINITY;
    float maximum = Float.NEGATIVE_INFINITY;
    for (Float point : points) {
      minimum = Math.min(minimum, point.floatValue());
      maximum = Math.max(maximum, point.floatValue());
    }
    float span = Math.max(0.0001f, maximum - minimum);
    float previousX = bounds.x();
    float previousY = bounds.bottom();
    for (int index = 0; index < points.size(); index++) {
      float x = bounds.x() + bounds.width() * index / Math.max(1, points.size() - 1);
      float normalized = (points.get(index).floatValue() - minimum) / span;
      float y = bounds.bottom() - normalized * bounds.height();
      if (index > 0) {
        context.drawLine(previousX, previousY, x, y, color, 2f, 0.96f);
      }
      previousX = x;
      previousY = y;
    }
  }

  static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
