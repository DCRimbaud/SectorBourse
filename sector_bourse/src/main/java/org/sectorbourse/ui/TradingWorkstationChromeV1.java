/*
 * 职责：为运行时和离屏预览提供共享圆角几何与悬停强调轮廓。
 * 边界：悬停强调只落在 4px 安全带、圆角边带或 gutter 内，不侵入正文、票据或表格安全区。
 * 失败语义：非有限尺寸拒绝计算；不生成旧装饰段或 ASCII 槽。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 交易工作台外壳的共享圆角玻璃几何与断点。 */
public final class TradingWorkstationChromeV1 {
  /** 面板内侧装饰带；所有内部边线和节点只能落在该带内。 */
  public static final float PANEL_CHROME_BAND = 4f;

  /** 面板内部第二层信号轨与数据内容之间的最小间距。 */
  public static final float PANEL_INNER_RAIL_INSET = 4f;

  /** 内部信号轨的像素容差，保证渲染器取整后仍不越过内容边界。 */
  public static final float PANEL_INNER_RAIL_TOLERANCE = 0.5f;

  /** 内部信号轨节点半径；节点和短桥仍完全落在面板 chrome band 内。 */
  public static final float PANEL_INNER_RAIL_NODE_RADIUS = 1.4f;

  /** 面板内容必须保留的内边距，必须明显大于装饰带。 */
  public static final float MIN_CONTENT_INSET = 6f;

  /** 1920x1080 母版固定圆角 token；其他分辨率只整体缩放。 */
  public static final float OUTER_RADIUS = 22f;

  public static final float PANEL_RADIUS = 18f;
  public static final float HEADER_RADIUS = 14f;
  public static final float MODAL_RADIUS = 22f;

  /** 外壳与命令栏的非对称八边形切角尺寸（逻辑像素）。 */
  public static final float SHELL_LARGE_CUT = 13f;

  public static final float SHELL_SMALL_CUT = 5f;
  public static final float HEADER_ARMOR_LARGE_CUT = 7f;
  public static final float HEADER_ARMOR_SMALL_CUT = 2f;

  /** 命令栏内部时间/资金/关闭卡片共用的稳定圆角。 */
  public static final float HEADER_CARD_RADIUS = 8f;

  /** 面板外沿的半透明玻璃包边：外圈冷色细线、浅蓝玻璃带与内侧白色高光。 */
  public static final float GLASS_RIM_OUTER_WIDTH = 1f;

  public static final float GLASS_RIM_OUTER_ALPHA = 0.30f;

  public static final float GLASS_RIM_TINT_WIDTH = 2.8f;

  public static final float GLASS_RIM_TINT_ALPHA = 0.46f;

  public static final int GLASS_RIM_TINT_RGB = 0xffcfe3f2;

  public static final float GLASS_RIM_HIGHLIGHT_WIDTH = 0.95f;

  public static final float GLASS_RIM_HIGHLIGHT_ALPHA = 0.72f;

  public static final int GLASS_RIM_HIGHLIGHT_RGB = 0xffffffff;

  /** 每条面板光束写入 6 个逻辑浮点数：x1、y1、x2、y2、带宽、透明度。 */
  public static final int LIGHT_BEAM_STRIDE = 6;

  /** 每块数据面板最多投射三束光：宽漫反射、细束和上沿短高光。 */
  public static final int MAX_PANEL_LIGHT_BEAMS = 3;

  /** 调用方为单块面板准备的光束缓冲长度。 */
  public static final int PANEL_LIGHT_FLOAT_COUNT = LIGHT_BEAM_STRIDE * MAX_PANEL_LIGHT_BEAMS;

  /** 面板流光从左向右扫过一次的周期；白光淡入淡出避免循环处跳变。 */
  public static final long LIGHT_FLOW_PERIOD_NANOS = 6_400_000_000L;

  private static final int ARC_STEPS = 10;

  /** 装饰段色调。 */
  public enum Tone {
    EDGE,
    ACCENT,
    INFO,
    WARM
  }

  /** 一条只用于视觉层的本地坐标线段。 */
  public static final class SegmentV1 {
    private final float x1;
    private final float y1;
    private final float x2;
    private final float y2;
    private final Tone tone;
    private final float alpha;

    private SegmentV1(float x1, float y1, float x2, float y2, Tone tone, float alpha) {
      this.x1 = x1;
      this.y1 = y1;
      this.x2 = x2;
      this.y2 = y2;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.alpha = clamp01(alpha);
    }

    public float x1() {
      return x1;
    }

    public float y1() {
      return y1;
    }

    public float x2() {
      return x2;
    }

    public float y2() {
      return y2;
    }

    public Tone tone() {
      return tone;
    }

    public float alpha() {
      return alpha;
    }
  }

  private TradingWorkstationChromeV1() {}

  /**
   * 把冷白装甲面板上的统一顶光写成有限条光带。
   *
   * <p>所有坐标都落在圆角安全带以内，并由调用方在 retained 内容之前绘制，因此不会压住文字、按钮或命中区域。 运行时 GL 与预览 Java2D
   * 只执行同一组几何，避免两边各自猜测光源方向。目标数组不足时直接拒绝， 不能生成半截光束。
   */
  public static int writePanelLightBeams(TradingWorkstationLayoutV1.Bounds bounds, float[] target) {
    return writePanelLightBeams(bounds, 0L, target);
  }

  /**
   * 生成当前动画时刻的面板流光。
   *
   * <p>光带只在圆角安全带内移动，进入和离开时由正弦包络淡入淡出；同尺寸面板按位置错开相位， 因此整个工作台像同一束冷色顶光依次扫过，而不是所有面板同时闪动。
   */
  public static int writePanelLightBeams(
      TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos, float[] target) {
    Objects.requireNonNull(bounds, "bounds");
    if (target == null || target.length < PANEL_LIGHT_FLOAT_COUNT) {
      throw new IllegalArgumentException("panel light target must hold three beams");
    }
    if (bounds.width() < 56f || bounds.height() < 28f) {
      return 0;
    }
    float radius = Math.min(PANEL_RADIUS, Math.min(bounds.width(), bounds.height()) * 0.5f);
    float left = bounds.x() + radius + 3f;
    float right = bounds.right() - radius - 3f;
    float top = bounds.y() + 4f;
    float bottom = bounds.bottom() - 4f;
    float width = right - left;
    float height = bottom - top;
    if (width < 24f || height < 12f) {
      return 0;
    }
    int offset = 0;
    float panelOffset =
        Math.floorMod((long) Math.round(bounds.x() * 0.31f + bounds.y() * 0.17f), 97L) / 97f;
    float flow = flowPhase(animationTimeNanos, panelOffset);
    float envelope = (float) Math.sin(Math.PI * flow);
    float flowCore = flow + 0.06f;
    if (flowCore >= 1f) {
      flowCore -= 1f;
    }
    float flowFine = flow + 0.43f;
    if (flowFine >= 1f) {
      flowFine -= 1f;
    }
    float sweep = Math.min(width * 0.055f, 34f);
    float centerX = left + width * (0.06f + 0.88f * flow);
    float x1 = Math.max(left, Math.min(right, centerX - sweep));
    float x2 = Math.max(left, Math.min(right, centerX + sweep));
    offset =
        writeBeam(
            target,
            offset,
            x1,
            top + height * 0.12f,
            x2,
            top + height * 0.56f,
            Math.min(16f, Math.max(7f, height * 0.10f)),
            0.022f * envelope);
    float coreX = left + width * (0.06f + 0.88f * flowCore);
    float coreSweep = Math.min(width * 0.020f, 12f);
    offset =
        writeBeam(
            target,
            offset,
            Math.max(left, coreX - coreSweep),
            top + height * 0.03f,
            Math.min(right, coreX + coreSweep),
            top + height * 0.76f,
            Math.min(4.2f, Math.max(1.8f, height * 0.030f)),
            0.24f * envelope);
    float fine = (float) Math.sin(Math.PI * flowFine);
    float fineX = left + width * (0.04f + 0.92f * flowFine);
    float fineSweep = Math.min(width * 0.010f, 6f);
    offset =
        writeBeam(
            target,
            offset,
            Math.max(left, fineX - fineSweep),
            top + height * 0.20f,
            Math.min(right, fineX + fineSweep),
            top + height * 0.88f,
            Math.min(1.5f, Math.max(1f, height * 0.011f)),
            0.16f * Math.max(0f, fine));
    return offset / LIGHT_BEAM_STRIDE;
  }

  /** 返回 hover 面板的圆角玻璃轮廓与短高光；不使用斜切、三角或菱点。 */
  public static List<SegmentV1> hoverAccentSegments(TradingWorkstationLayoutV1.Bounds bounds) {
    Objects.requireNonNull(bounds, "bounds");
    if (bounds.width() < 24f || bounds.height() < 18f) {
      return Collections.emptyList();
    }
    List<SegmentV1> segments = new ArrayList<SegmentV1>();
    float radius = Math.min(PANEL_RADIUS, Math.min(bounds.width(), bounds.height()) * 0.5f);
    addRoundedOutline(segments, bounds, 0.85f, radius, Tone.ACCENT, 0.72f);
    addRoundedOutline(segments, bounds, 2.35f, radius, Tone.INFO, 0.20f);
    float left = bounds.x() + 1.25f;
    float top = bounds.y() + 1.25f;
    float right = bounds.right() - 1.25f;
    float bottom = bounds.bottom() - 1.25f;
    float corner = Math.max(0f, Math.min(radius, Math.min(right - left, bottom - top) * 0.5f));
    float run = Math.min(34f, Math.max(12f, bounds.width() * 0.14f));
    add(
        segments,
        left + corner + 3f,
        top + 1.55f,
        Math.min(right - corner - 3f, left + corner + 3f + run),
        top + 1.55f,
        Tone.INFO,
        0.34f);
    add(
        segments,
        Math.max(left + corner + 3f, right - corner - 3f - run * 0.7f),
        bottom - 1.55f,
        right - corner - 3f,
        bottom - 1.55f,
        Tone.WARM,
        0.28f);
    return Collections.unmodifiableList(segments);
  }

  /** 测试与审查用：判断装饰段只落在 chrome 安全带、圆角边带或 gutter。 */
  static boolean isShellOnly(TradingWorkstationLayoutV1 layout, SegmentV1 segment) {
    return isShellOnly(layout, null, segment);
  }

  static boolean isShellOnly(
      TradingWorkstationLayoutV1 layout,
      TradingWorkstationLayoutV1.Bounds inspectorBounds,
      SegmentV1 segment) {
    for (int index = 0; index <= 4; index++) {
      float ratio = index / 4f;
      float x = segment.x1 + (segment.x2 - segment.x1) * ratio;
      float y = segment.y1 + (segment.y2 - segment.y1) * ratio;
      if (!pointInAllowedBand(layout, inspectorBounds, x, y)) {
        return false;
      }
    }
    return true;
  }

  private static void addRoundedOutline(
      List<SegmentV1> segments,
      TradingWorkstationLayoutV1.Bounds bounds,
      float inset,
      float radius,
      Tone tone,
      float alpha) {
    float left = bounds.x() + inset;
    float top = bounds.y() + inset;
    float right = bounds.right() - inset;
    float bottom = bounds.bottom() - inset;
    float width = right - left;
    float height = bottom - top;
    if (width <= 2f || height <= 2f) {
      return;
    }
    float corner = Math.max(0f, Math.min(radius, Math.min(width, height) * 0.5f));
    if (corner <= 0.5f) {
      add(segments, left, top, right, top, tone, alpha);
      add(segments, right, top, right, bottom, tone, alpha);
      add(segments, right, bottom, left, bottom, tone, alpha);
      add(segments, left, bottom, left, top, tone, alpha);
      return;
    }
    add(segments, left + corner, top, right - corner, top, tone, alpha);
    add(segments, right, top + corner, right, bottom - corner, tone, alpha);
    add(segments, right - corner, bottom, left + corner, bottom, tone, alpha);
    add(segments, left, bottom - corner, left, top + corner, tone, alpha);
    addArc(segments, right - corner, top + corner, corner, -Math.PI * 0.5, tone, alpha);
    addArc(segments, right - corner, bottom - corner, corner, 0.0, tone, alpha);
    addArc(segments, left + corner, bottom - corner, corner, Math.PI * 0.5, tone, alpha);
    addArc(segments, left + corner, top + corner, corner, Math.PI, tone, alpha);
  }

  private static void addArc(
      List<SegmentV1> segments,
      float centerX,
      float centerY,
      float radius,
      double startAngle,
      Tone tone,
      float alpha) {
    if (!(radius > 0.5f)) {
      return;
    }
    float previousX = centerX + (float) Math.cos(startAngle) * radius;
    float previousY = centerY + (float) Math.sin(startAngle) * radius;
    for (int step = 1; step <= ARC_STEPS; step++) {
      double angle = startAngle + (Math.PI * 0.5) * step / ARC_STEPS;
      float x = centerX + (float) Math.cos(angle) * radius;
      float y = centerY + (float) Math.sin(angle) * radius;
      add(segments, previousX, previousY, x, y, tone, alpha);
      previousX = x;
      previousY = y;
    }
  }

  private static void add(
      List<SegmentV1> segments, float x1, float y1, float x2, float y2, Tone tone, float alpha) {
    if (Math.abs(x2 - x1) < 0.01f && Math.abs(y2 - y1) < 0.01f) {
      return;
    }
    segments.add(new SegmentV1(x1, y1, x2, y2, tone, alpha));
  }

  private static float flowPhase(long animationTimeNanos, float offset) {
    long wrapped = Math.floorMod(animationTimeNanos, LIGHT_FLOW_PERIOD_NANOS);
    float phase = wrapped / (float) LIGHT_FLOW_PERIOD_NANOS;
    float combined = phase + offset;
    return combined - (float) Math.floor(combined);
  }

  private static int writeBeam(
      float[] target,
      int offset,
      float x1,
      float y1,
      float x2,
      float y2,
      float width,
      float alpha) {
    target[offset++] = x1;
    target[offset++] = y1;
    target[offset++] = x2;
    target[offset++] = y2;
    target[offset++] = Math.max(0f, width);
    target[offset++] = clamp01(alpha);
    return offset;
  }

  private static boolean pointInAllowedBand(
      TradingWorkstationLayoutV1 layout,
      TradingWorkstationLayoutV1.Bounds inspectorBounds,
      float x,
      float y) {
    float width = layout.header().width();
    float height = layout.windowHeight();
    if (x < 0f || y < 0f || x > width || y > height) {
      return false;
    }
    if (x <= PANEL_CHROME_BAND
        || y <= PANEL_CHROME_BAND
        || x >= width - PANEL_CHROME_BAND
        || y >= height - PANEL_CHROME_BAND) {
      return true;
    }
    if (inRoundedCornerBand(0f, 0f, width, height, OUTER_RADIUS, x, y, PANEL_CHROME_BAND)) {
      return true;
    }
    if (inVerticalGutter(layout, x) || inHorizontalGutter(layout, y, x)) {
      return true;
    }
    List<TradingWorkstationLayoutV1.Bounds> regions = contentRegions(layout);
    if (inspectorBounds != null) {
      regions.add(inspectorBounds);
    }
    for (TradingWorkstationLayoutV1.Bounds bounds : regions) {
      if (bounds.width() <= 0f || bounds.height() <= 0f) {
        continue;
      }
      if (inInsetRail(bounds, x, y)) {
        return true;
      }
      if (inRoundedCornerBand(
          bounds.x(),
          bounds.y(),
          bounds.width(),
          bounds.height(),
          PANEL_RADIUS,
          x,
          y,
          PANEL_CHROME_BAND)) {
        return true;
      }
      float horizontalDistance = Math.min(Math.abs(x - bounds.x()), Math.abs(x - bounds.right()));
      float verticalDistance = Math.min(Math.abs(y - bounds.y()), Math.abs(y - bounds.bottom()));
      if (x >= bounds.x()
          && x <= bounds.right()
          && y >= bounds.y()
          && y <= bounds.bottom()
          && (horizontalDistance <= PANEL_CHROME_BAND || verticalDistance <= PANEL_CHROME_BAND)) {
        return true;
      }
    }
    return false;
  }

  private static boolean inRoundedCornerBand(
      float left,
      float top,
      float width,
      float height,
      float requestedRadius,
      float x,
      float y,
      float tolerance) {
    float radius = Math.min(requestedRadius, Math.min(width, height) * 0.5f);
    if (radius <= 0.5f) {
      return false;
    }
    float right = left + width;
    float bottom = top + height;
    if (x <= left + radius && y <= top + radius) {
      return nearCorner(x, y, left + radius, top + radius, radius, tolerance);
    }
    if (x >= right - radius && y <= top + radius) {
      return nearCorner(x, y, right - radius, top + radius, radius, tolerance);
    }
    if (x >= right - radius && y >= bottom - radius) {
      return nearCorner(x, y, right - radius, bottom - radius, radius, tolerance);
    }
    if (x <= left + radius && y >= bottom - radius) {
      return nearCorner(x, y, left + radius, bottom - radius, radius, tolerance);
    }
    return false;
  }

  private static boolean nearCorner(
      float x, float y, float centerX, float centerY, float radius, float tolerance) {
    double distance = Math.hypot(x - centerX, y - centerY);
    return Math.abs(distance - radius) <= tolerance;
  }

  private static boolean inInsetRail(TradingWorkstationLayoutV1.Bounds bounds, float x, float y) {
    if (bounds.width() < 32f || bounds.height() < 42f) {
      return false;
    }
    float left = bounds.x() + PANEL_INNER_RAIL_INSET;
    float right = bounds.right() - PANEL_INNER_RAIL_INSET;
    float top = bounds.y() + 12f;
    float bottom = bounds.bottom() - 12f;
    if (y < top || y > bottom) {
      return false;
    }
    float footprint = Math.max(PANEL_INNER_RAIL_TOLERANCE, PANEL_INNER_RAIL_NODE_RADIUS + 0.1f);
    return Math.abs(x - left) <= footprint || Math.abs(x - right) <= footprint;
  }

  private static boolean inVerticalGutter(TradingWorkstationLayoutV1 layout, float x) {
    float half = TradingWorkstationLayoutV1.GUTTER * 0.5f;
    if (layout.marketWatch().width() > 0f
        && Math.abs(x - (layout.marketWatch().right() + half)) <= half) {
      return true;
    }
    return layout.ticket().width() > 0f && Math.abs(x - (layout.ticket().x() - half)) <= half;
  }

  private static boolean inHorizontalGutter(TradingWorkstationLayoutV1 layout, float y, float x) {
    float half = TradingWorkstationLayoutV1.GUTTER * 0.5f;
    return x >= layout.quote().x()
        && x <= layout.quote().right()
        && Math.abs(y - (layout.quote().bottom() + half)) <= half;
  }

  private static List<TradingWorkstationLayoutV1.Bounds> contentRegions(
      TradingWorkstationLayoutV1 layout) {
    List<TradingWorkstationLayoutV1.Bounds> regions =
        new ArrayList<TradingWorkstationLayoutV1.Bounds>();
    regions.add(layout.header());
    regions.add(layout.marketWatch());
    regions.add(layout.quote());
    regions.add(layout.chart());
    regions.add(layout.ticket());
    return regions;
  }

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }
}
