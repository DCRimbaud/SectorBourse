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
  /** 共享装甲轮廓固定为八个顶点，每个顶点保存 x、y 两个局部坐标。 */
  public static final int ARMOR_POLYGON_FLOAT_COUNT = 16;

  /** 命令栏倒角每段按 x1、y1、x2、y2、alpha、宽度、层类型顺序写入缓冲。 */
  public static final int ARMOR_BEVEL_STRIDE = 7;

  public static final int ARMOR_BEVEL_MAX_SEGMENTS = 7;
  public static final int ARMOR_BEVEL_FLOAT_COUNT = ARMOR_BEVEL_STRIDE * ARMOR_BEVEL_MAX_SEGMENTS;
  public static final int ARMOR_BEVEL_X1 = 0;
  public static final int ARMOR_BEVEL_Y1 = 1;
  public static final int ARMOR_BEVEL_X2 = 2;
  public static final int ARMOR_BEVEL_Y2 = 3;
  public static final int ARMOR_BEVEL_ALPHA = 4;
  public static final int ARMOR_BEVEL_WIDTH = 5;
  public static final int ARMOR_BEVEL_LAYER = 6;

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

  /** 工作台一级面板的主切角；与 5.6px 装甲厚度一起建立清楚的凹凸边框。 */
  public static final float PANEL_LARGE_CUT = 12f;

  /** 主切角对角的短切角，保留原版装甲不对称轮廓而不退化成圆角矩形。 */
  public static final float PANEL_SMALL_CUT = 4f;

  /** 一级容器装甲框的三段实色厚度：蓝色外沿、亮色倒角、深色内槽。 */
  public static final float PANEL_ARMOR_OUTER_BAND = 2.2f;

  public static final float PANEL_ARMOR_HIGHLIGHT_BAND = 1.2f;
  public static final float PANEL_ARMOR_CHANNEL_BAND = 2.2f;
  public static final float PANEL_ARMOR_TOTAL_BAND =
      PANEL_ARMOR_OUTER_BAND + PANEL_ARMOR_HIGHLIGHT_BAND + PANEL_ARMOR_CHANNEL_BAND;
  public static final float PANEL_ARMOR_HIGHLIGHT_ALPHA_DARK = 0.78f;
  public static final float PANEL_ARMOR_HIGHLIGHT_ALPHA_LIGHT = 0.90f;
  public static final float PANEL_ARMOR_CHANNEL_ALPHA = 0.98f;

  /** 命令栏阴影、外周收边与内面描边的相对强度，Java2D 与 OpenGL 必须读取同一组值。 */
  public static final float HEADER_ARMOR_SHADOW_ALPHA = 0.88f;

  public static final float HEADER_ARMOR_OUTER_EDGE_ALPHA = 0.96f;
  public static final float HEADER_ARMOR_FACE_EDGE_ALPHA = 0.62f;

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

  /** 装饰段色调。 */
  public enum Tone {
    EDGE,
    ACCENT,
    INFO,
    WARM
  }

  /** 命令栏倒角线段使用的固定语义层；实机与预览分别把层映射到同一调色板 token。 */
  public enum ArmorBevelLayerV1 {
    HALO_OUTER,
    HALO_INNER,
    LIGHT,
    HIGHLIGHT,
    SHADE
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

  /** 小切角经多层内缩后保留的最小可见斜边，防止顶层面层退化成直角。 */
  private static final float MIN_VISIBLE_ARMOR_CUT = 0.5f;

  /**
   * 计算装甲环带在斜切边上的平行内缩切角。
   *
   * <p>外框向内收 {@code horizontalInset} / {@code verticalInset} 后，若直接减掉两者之和，斜切边会与 外层完全共线；OpenGL 固定管线与
   * Java2D 先后对两条同线边做抗锯齿时，两层覆盖率相乘会让底层背景从斜边透出。这里按平均法向内缩推导平行线： {@code cut' = cut + normal * sqrt(2) -
   * horizontal - vertical}，其中 {@code normal = (horizontal + vertical) / 2}。 当原始切角非零但计算结果小于可见阈值时，保留
   * {@link #MIN_VISIBLE_ARMOR_CUT}，避免小切角在面层突然退化成直角并与外圈斜面错位。
   */
  public static float insetArmorRingCut(float cut, float horizontalInset, float verticalInset) {
    float safeCut = Float.isFinite(cut) ? Math.max(0f, cut) : 0f;
    if (!(safeCut > 0f)) {
      return 0f;
    }
    float horizontal = Float.isFinite(horizontalInset) ? Math.max(0f, horizontalInset) : 0f;
    float vertical = Float.isFinite(verticalInset) ? Math.max(0f, verticalInset) : 0f;
    float normalOffset = (horizontal + vertical) * 0.5f;
    float parallelCut = safeCut + normalOffset * (float) Math.sqrt(2.0) - horizontal - vertical;
    return Math.min(safeCut, Math.max(MIN_VISIBLE_ARMOR_CUT, parallelCut));
  }

  /**
   * 计算最终面层相对暗槽边界的平行切角内缩。
   *
   * <p>面层与环带共用同一平行内缩公式，任一层若在倒角处重新与下层共线，覆盖率抗锯齿仍会叠加出 背景缝。保留独立命名只用于表达“最终面层”的职责，不再维护另一套几何公式。
   */
  public static float insetArmorFaceCut(float cut, float horizontalInset, float verticalInset) {
    return insetArmorRingCut(cut, horizontalInset, verticalInset);
  }

  /**
   * 把切角装甲轮廓写入调用方复用的局部坐标缓冲。
   *
   * <p>顶点从左上切角的顶边起点开始顺时针写入八个 (x, y)，坐标轴与布局一致为 y 向下。四个切角收到短边 45%
   * 的上限内，防止窄小的卡片或弹窗因切角相交而产生翻转三角面；零切角仍生成普通矩形。输入非有限值、尺寸非正或缓冲不足时返回 {@code false}，调用方不得继续绘制残留顶点。实机
   * OpenGL 与离屏 Java2D 必须共用此函数，不能各自维护另一份顶点公式。
   */
  public static boolean writeArmorPolygon(
      float[] output,
      float x,
      float y,
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft) {
    if (output == null
        || output.length < ARMOR_POLYGON_FLOAT_COUNT
        || !Float.isFinite(x)
        || !Float.isFinite(y)
        || !Float.isFinite(width)
        || !Float.isFinite(height)
        || width <= 0f
        || height <= 0f) {
      return false;
    }
    float limit = Math.min(width, height) * 0.45f;
    float tl = clampCut(topLeft, limit);
    float tr = clampCut(topRight, limit);
    float br = clampCut(bottomRight, limit);
    float bl = clampCut(bottomLeft, limit);
    output[0] = x + tl;
    output[1] = y;
    output[2] = x + width - tr;
    output[3] = y;
    output[4] = x + width;
    output[5] = y + tr;
    output[6] = x + width;
    output[7] = y + height - br;
    output[8] = x + width - br;
    output[9] = y + height;
    output[10] = x + bl;
    output[11] = y + height;
    output[12] = x;
    output[13] = y + height - bl;
    output[14] = x;
    output[15] = y + tl;
    return true;
  }

  /**
   * 把命令栏装甲的迎光、反射和阴影线段写入调用方复用缓冲。
   *
   * <p>返回实际写入的线段数，每段按 {@link #ARMOR_BEVEL_STRIDE} 布局；坐标仍为 y 向下的局部空间， alpha 是相对整体强度的乘法系数，层枚举序号存入
   * {@link #ARMOR_BEVEL_LAYER}。顶部外沿使用三层冷光， 左侧只保留外晕与亮线，内层上下各一条高光/阴影；这些比例由实机和预览共享，调用方只负责把层映射到现有颜色
   * token 并提交绘制。尺寸非法、缓冲不足或线段退化时返回零或更少段，不输出反向坐标。
   */
  public static int writeArmorBevel(
      float[] output, float x, float y, float width, float height, float largeCut, float smallCut) {
    if (output == null
        || output.length < ARMOR_BEVEL_FLOAT_COUNT
        || !Float.isFinite(x)
        || !Float.isFinite(y)
        || !Float.isFinite(width)
        || !Float.isFinite(height)
        || width <= 0f
        || height <= 0f) {
      return 0;
    }
    float limit = Math.min(width, height) * 0.45f;
    float large = clampCut(largeCut, limit);
    float small = clampCut(smallCut, limit);
    float outerInset = 1.1f;
    float innerInset = 3.2f;
    int count = 0;
    count =
        writeBevelSegment(
            output,
            count,
            x + large + outerInset,
            y + outerInset,
            x + width - small - outerInset,
            y + outerInset,
            0.13f,
            4.5f,
            ArmorBevelLayerV1.HALO_OUTER);
    count =
        writeBevelSegment(
            output,
            count,
            x + large + outerInset,
            y + outerInset,
            x + width - small - outerInset,
            y + outerInset,
            0.40f,
            2.2f,
            ArmorBevelLayerV1.HALO_INNER);
    count =
        writeBevelSegment(
            output,
            count,
            x + large + outerInset,
            y + outerInset,
            x + width - small - outerInset,
            y + outerInset,
            0.92f,
            1.1f,
            ArmorBevelLayerV1.LIGHT);
    count =
        writeBevelSegment(
            output,
            count,
            x + outerInset,
            y + large + outerInset,
            x + outerInset,
            y + height - small - outerInset,
            0.13f,
            4.5f,
            ArmorBevelLayerV1.HALO_OUTER);
    count =
        writeBevelSegment(
            output,
            count,
            x + outerInset,
            y + large + outerInset,
            x + outerInset,
            y + height - small - outerInset,
            0.82f,
            1.1f,
            ArmorBevelLayerV1.LIGHT);
    count =
        writeBevelSegment(
            output,
            count,
            x + large + innerInset,
            y + innerInset,
            x + width - small - innerInset,
            y + innerInset,
            0.95f,
            1.0f,
            ArmorBevelLayerV1.HIGHLIGHT);
    count =
        writeBevelSegment(
            output,
            count,
            x + small + innerInset,
            y + height - innerInset,
            x + width - large - innerInset,
            y + height - innerInset,
            0.86f,
            1.0f,
            ArmorBevelLayerV1.SHADE);
    return count;
  }

  /** 按面板短边夹紧主切角，避免小面板削角过度，也避免大面板只有 1px 圆角观感。 */
  public static float panelLargeCut(float width, float height, float requestedRadius) {
    float safeWidth = Float.isFinite(width) ? Math.max(0f, width) : 0f;
    float safeHeight = Float.isFinite(height) ? Math.max(0f, height) : 0f;
    float requested = Float.isFinite(requestedRadius) ? Math.max(0f, requestedRadius) : 0f;
    if (safeWidth <= 0f || safeHeight <= 0f || requested <= 0f) {
      return 0f;
    }
    return Math.max(
        2f,
        Math.min(PANEL_LARGE_CUT, Math.min(requested, Math.min(safeWidth, safeHeight) * 0.18f)));
  }

  /** 返回与主切角配对的小切角；内层缩进后允许归零，保持闭合凸八边形不自交。 */
  public static float panelSmallCut(float largeCut, float inset) {
    float shrink = Float.isFinite(inset) ? Math.max(0f, inset) * 2f : 0f;
    return Math.max(0f, Math.min(PANEL_SMALL_CUT, Math.max(0f, largeCut) * 0.34f) - shrink);
  }

  /** 返回 hover 面板的切角装甲轮廓与短高光，几何与静态面板厚度框保持同形。 */
  public static List<SegmentV1> hoverAccentSegments(TradingWorkstationLayoutV1.Bounds bounds) {
    Objects.requireNonNull(bounds, "bounds");
    if (bounds.width() < 24f || bounds.height() < 18f) {
      return Collections.emptyList();
    }
    List<SegmentV1> segments = new ArrayList<SegmentV1>();
    addArmorOutline(segments, bounds, 0.85f, Tone.ACCENT, 0.72f);
    addArmorOutline(segments, bounds, 2.35f, Tone.INFO, 0.20f);
    float left = bounds.x() + 1.25f;
    float top = bounds.y() + 1.25f;
    float right = bounds.right() - 1.25f;
    float bottom = bounds.bottom() - 1.25f;
    float corner = panelLargeCut(right - left, bottom - top, PANEL_RADIUS);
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

  private static void addArmorOutline(
      List<SegmentV1> segments,
      TradingWorkstationLayoutV1.Bounds bounds,
      float inset,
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
    float large = panelLargeCut(width, height, Math.max(0f, PANEL_RADIUS - inset));
    float small = panelSmallCut(PANEL_LARGE_CUT, inset);
    if (large <= 0.5f) {
      add(segments, left, top, right, top, tone, alpha);
      add(segments, right, top, right, bottom, tone, alpha);
      add(segments, right, bottom, left, bottom, tone, alpha);
      add(segments, left, bottom, left, top, tone, alpha);
      return;
    }
    add(segments, left + large, top, right - small, top, tone, alpha);
    add(segments, right - small, top, right, top + small, tone, alpha);
    add(segments, right, top + small, right, bottom - large, tone, alpha);
    add(segments, right, bottom - large, right - large, bottom, tone, alpha);
    add(segments, right - large, bottom, left + small, bottom, tone, alpha);
    add(segments, left + small, bottom, left, bottom - small, tone, alpha);
    add(segments, left, bottom - small, left, top + large, tone, alpha);
    add(segments, left, top + large, left + large, top, tone, alpha);
  }

  private static void add(
      List<SegmentV1> segments, float x1, float y1, float x2, float y2, Tone tone, float alpha) {
    if (Math.abs(x2 - x1) < 0.01f && Math.abs(y2 - y1) < 0.01f) {
      return;
    }
    segments.add(new SegmentV1(x1, y1, x2, y2, tone, alpha));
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
    if (inArmorCornerBand(
        0f, 0f, width, height, SHELL_LARGE_CUT, SHELL_SMALL_CUT, x, y, PANEL_CHROME_BAND)) {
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
      float large = panelLargeCut(bounds.width(), bounds.height(), PANEL_RADIUS);
      float small = panelSmallCut(large, 0f);
      if (inArmorCornerBand(
          bounds.x(),
          bounds.y(),
          bounds.width(),
          bounds.height(),
          large,
          small,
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

  private static boolean inArmorCornerBand(
      float left,
      float top,
      float width,
      float height,
      float large,
      float small,
      float x,
      float y,
      float tolerance) {
    if (large <= 0.5f || width <= 2f || height <= 2f) {
      return false;
    }
    float right = left + width;
    float bottom = top + height;
    return nearSegment(x, y, right - small, top, right, top + small, tolerance)
        || nearSegment(x, y, right, bottom - large, right - large, bottom, tolerance)
        || nearSegment(x, y, left + small, bottom, left, bottom - small, tolerance)
        || nearSegment(x, y, left, top + large, left + large, top, tolerance);
  }

  private static boolean nearSegment(
      float x, float y, float x1, float y1, float x2, float y2, float tolerance) {
    float dx = x2 - x1;
    float dy = y2 - y1;
    float lengthSquared = dx * dx + dy * dy;
    if (lengthSquared <= 1.0e-6f) {
      return Math.hypot(x - x1, y - y1) <= tolerance;
    }
    float ratio = Math.max(0f, Math.min(1f, ((x - x1) * dx + (y - y1) * dy) / lengthSquared));
    return Math.hypot(x - (x1 + dx * ratio), y - (y1 + dy * ratio)) <= tolerance;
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
    if (layout.quote().width() <= 0f || layout.quote().height() <= 0f) {
      // 行情页已移除顶部信息条，不存在其下方的水平 gutter；不能把 chart 顶边误判成装饰带。
      return false;
    }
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

  private static float clampCut(float value, float limit) {
    if (!Float.isFinite(value) || value <= 0f || !(limit > 0f)) {
      return 0f;
    }
    return Math.min(value, limit);
  }

  private static int writeBevelSegment(
      float[] output,
      int count,
      float x1,
      float y1,
      float x2,
      float y2,
      float alpha,
      float width,
      ArmorBevelLayerV1 layer) {
    if (count >= ARMOR_BEVEL_MAX_SEGMENTS) {
      return count;
    }
    boolean horizontal = Math.abs(y2 - y1) < 0.01f && x2 - x1 > 0.01f;
    boolean vertical = Math.abs(x2 - x1) < 0.01f && y2 - y1 > 0.01f;
    if (!Float.isFinite(x1)
        || !Float.isFinite(y1)
        || !Float.isFinite(x2)
        || !Float.isFinite(y2)
        || (!horizontal && !vertical)) {
      return count;
    }
    int offset = count * ARMOR_BEVEL_STRIDE;
    output[offset + ARMOR_BEVEL_X1] = x1;
    output[offset + ARMOR_BEVEL_Y1] = y1;
    output[offset + ARMOR_BEVEL_X2] = x2;
    output[offset + ARMOR_BEVEL_Y2] = y2;
    output[offset + ARMOR_BEVEL_ALPHA] = alpha;
    output[offset + ARMOR_BEVEL_WIDTH] = width;
    output[offset + ARMOR_BEVEL_LAYER] = layer.ordinal();
    return count + 1;
  }
}
