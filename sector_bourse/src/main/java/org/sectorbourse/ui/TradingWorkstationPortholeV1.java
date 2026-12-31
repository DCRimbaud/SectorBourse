/*
 * 职责：按真实内容测量结果计算非滚动摘要区剩余的“飞船舷窗”观察区，不读取业务状态或像素。
 * 输入/输出：可用区域与已测量内容底部输出可绘制舷窗边界；空间不足返回 null。
 * 不变量：舷窗始终位于已测量内容下方并保留边距；剩余高度低于最小可见高度时整体隐藏。
 * 边界：只做纯几何计算，不绘制、不持有节点、不缓存运行时状态。
 * 失败语义：非有限坐标或负内容高度立即拒绝；非正可用区域返回 null。
 */
package org.sectorbourse.ui;

/** 交易工作台“飞船舷窗”观察区的共享剩余空间几何。 */
public final class TradingWorkstationPortholeV1 {
  /** 剩余高度低于该值时整个舷窗隐藏，避免出现压扁的窄条。 */
  public static final float MIN_VISIBLE_HEIGHT = 84f;

  /** 舷窗与可用区域左右边缘的水平内边距。 */
  public static final float SIDE_MARGIN = 18f;

  /** 舷窗顶部与已测量内容底部之间的间隔。 */
  public static final float CONTENT_GAP = 12f;

  /** 舷窗底部到底部边缘的留白，同时保证运行时 GL 分片填充的底边高度足够。 */
  public static final float BOTTOM_MARGIN = 36f;

  /** 太窄的区域没有观察价值，直接隐藏。 */
  public static final float MIN_VISIBLE_WIDTH = 140f;

  /** 大舷窗开口的圆角半径上限（逻辑像素）；大窗保持足够圆弧，小窗不再被拉到同一上限。 */
  public static final float OPENING_RADIUS = 64f;

  /**
   * 开口圆角相对短边的比例。
   *
   * <p>大舷窗仍由 {@link #OPENING_RADIUS} 限幅为 64px；小舷窗按短边 24% 收敛到约 20–30px， 保留更多直线窗段，避免所有尺寸都退化成圆头胶囊。
   */
  public static final float OPENING_RADIUS_RATIO = 0.24f;

  /** 窗口金属框带宽度（逻辑像素）；预览与运行时共用。 */
  public static final float FRAME_BAND = 6f;

  /** 窗口外沿倒角描边距离开口边缘的距离。 */
  public static final float FRAME_OUTER_OFFSET = 6.5f;

  /** 窗口内侧高光描边距离开口边缘的内缩距离。 */
  public static final float FRAME_HIGHLIGHT_INSET = 2.2f;

  /** 舷窗内最薄白色玻璃层的透明度下限（5%）。 */
  public static final float GLASS_WHITE_MIN_ALPHA = 0.05f;

  /** 舷窗内白色玻璃层的呼吸透明度上限（10%）。 */
  public static final float GLASS_WHITE_MAX_ALPHA = 0.10f;

  /** 舷窗顶部呼吸高光透明度上限；与白色基底层叠加后总白度不超过 15%。 */
  public static final float GLASS_SHEEN_MAX_ALPHA = 0.05f;

  /** 极小蓝绿色染色透明度下限，只用于让透明玻璃有轻微冷色反光。 */
  public static final float GLASS_TINT_MIN_ALPHA = 0.015f;

  /** 蓝绿色染色透明度上限。 */
  public static final float GLASS_TINT_MAX_ALPHA = 0.045f;

  /** 玻璃内缘流光透明度下限。 */
  public static final float GLASS_RIM_MIN_ALPHA = 0.10f;

  /** 玻璃内缘流光透明度上限。 */
  public static final float GLASS_RIM_MAX_ALPHA = 0.32f;

  /** 玻璃冷色染色（蓝绿），只叠加低透明度反光，不替代白色主材。 */
  public static final int GLASS_TINT_RGB = 0x62bfca;

  /** 观景台状态条展示的玻璃反光强度；预览与运行时共用同一显示值，避免两套文案漂移。 */
  public static final int DISPLAY_GLASS_REFLECTION_PERCENT =
      PortholeVisualSettingsV1.DEFAULT_GLASS_REFLECTION_PERCENT;

  /** 呼吸灯光周期：7.2 秒完成一次从暗到亮再回暗的缓慢过渡。 */
  public static final long BREATH_PERIOD_NANOS = 7_200_000_000L;

  /** 运行时环形面板网格每个圆角的采样步数；固定值保证帧间顶点顺序稳定。 */
  public static final int RING_CORNER_STEPS = 24;

  /** 舷窗玻璃反光条带每条写入 x1、y1、x2、y2、带宽、透明度六个浮点数。 */
  public static final int GLASS_REFLECTION_STRIDE = 6;

  /** 玻璃内最多投射两条平行反光带，保持克制且不遮挡窗外主体。 */
  public static final int MAX_GLASS_REFLECTION_BANDS = 2;

  /** 宽柔光带最大透明度；用于大面积环境反光而不盖住窗外主体。 */
  public static final float GLASS_REFLECTION_WIDE_MAX_ALPHA = 0.065f;

  /** 窄高光核心最大透明度；只用于一条细亮边，不能扩展成整块白色遮罩。 */
  public static final float GLASS_REFLECTION_MAX_ALPHA = 0.34f;

  /** 调用方为舷窗反光准备的最小浮点缓冲长度。 */
  public static final int GLASS_REFLECTION_FLOAT_COUNT =
      GLASS_REFLECTION_STRIDE * MAX_GLASS_REFLECTION_BANDS;

  /** 玻璃流光扫过一次的周期。 */
  public static final long GLASS_FLOW_PERIOD_NANOS = 5_600_000_000L;

  /** 内容下方嵌入式舷窗的最大宽度；超宽页面右对齐收束，不能再次吞掉主内容区域。 */
  public static final float MAX_INLINE_WIDTH = 720f;

  /** 内容下方嵌入式舷窗的最大高度；主页面与侧栏共用这一上限。 */
  public static final float MAX_INLINE_HEIGHT = 190f;

  /** 环形面板单帧最多写入的浮点数（xy 交错、外/内顶点成对）。 */
  public static final int RING_VERTEX_FLOATS = 4 * (4 * RING_CORNER_STEPS + 5);

  private static final float[] RING_COSINE = new float[RING_CORNER_STEPS + 1];
  private static final float[] RING_SINE = new float[RING_CORNER_STEPS + 1];

  static {
    double stepAngle = Math.PI * 0.5d / RING_CORNER_STEPS;
    for (int step = 0; step <= RING_CORNER_STEPS; step++) {
      double angle = stepAngle * step;
      RING_COSINE[step] = (float) Math.cos(angle);
      RING_SINE[step] = (float) Math.sin(angle);
    }
  }

  private TradingWorkstationPortholeV1() {}

  /**
   * 计算投射在舷窗玻璃上的两条冷色反光带。
   *
   * <p>反光带完整限制在圆角开口的安全矩形内，不会越过金属框，也不会触碰玻璃外的仪表文字。 运行时 GL 与离线 Java2D 共用同一几何和透明度，渲染后端只负责把线段展开为带宽。
   */
  public static int writeGlassReflectionBands(
      float x, float y, float width, float height, float[] target) {
    return writeGlassReflectionBands(x, y, width, height, 0L, target);
  }

  /** 生成当前时刻的两条玻璃流光；光带在安全区内循环平移，并在两端淡入淡出。 */
  public static int writeGlassReflectionBands(
      float x, float y, float width, float height, long animationTimeNanos, float[] target) {
    requireFinite(x, "x");
    requireFinite(y, "y");
    requireFinite(width, "width");
    requireFinite(height, "height");
    if (target == null || target.length < GLASS_REFLECTION_FLOAT_COUNT) {
      throw new IllegalArgumentException("glass reflection target must hold two bands");
    }
    if (width <= 80f || height <= 56f) {
      return 0;
    }
    float radius = openingRadius(width, height);
    float left = x + radius + 5f;
    float right = x + width - radius - 5f;
    float top = y + 8f;
    float bottom = y + height - 8f;
    if (right - left < 36f || bottom - top < 28f) {
      return 0;
    }
    int offset = 0;
    long wrapped = Math.floorMod(animationTimeNanos, GLASS_FLOW_PERIOD_NANOS);
    float phase = wrapped / (float) GLASS_FLOW_PERIOD_NANOS;
    float envelope = (float) Math.sin(Math.PI * phase);
    float span = right - left;
    float center = left + span * (0.06f + 0.88f * phase);
    float slant = Math.min(span * 0.18f, 180f);
    float outerX1 = Math.max(left, Math.min(right, center - slant * 0.5f));
    float outerX2 = Math.max(left, Math.min(right, center + slant * 0.5f));
    offset =
        writeBand(
            target,
            offset,
            outerX1,
            top + (bottom - top) * 0.10f,
            outerX2,
            top + (bottom - top) * 0.70f,
            Math.min(18f, Math.max(7f, width * 0.025f)),
            GLASS_REFLECTION_WIDE_MAX_ALPHA * envelope);
    float coreCenter = left + span * (0.06f + 0.88f * ((phase + 0.08f) % 1f));
    float coreSlant = Math.min(span * 0.10f, 96f);
    offset =
        writeBand(
            target,
            offset,
            Math.max(left, coreCenter - coreSlant * 0.5f),
            top + (bottom - top) * 0.03f,
            Math.min(right, coreCenter + coreSlant * 0.5f),
            top + (bottom - top) * 0.62f,
            Math.min(5f, Math.max(2f, width * 0.006f)),
            GLASS_REFLECTION_MAX_ALPHA * envelope);
    return offset / GLASS_REFLECTION_STRIDE;
  }

  /**
   * 返回舷窗开口与金属框共享的圆角半径。
   *
   * @param width 开口宽度
   * @param height 开口高度
   * @return 不超过短边一半并保留 2px 直边的圆角半径
   */
  public static float openingRadius(float width, float height) {
    requireFinite(width, "width");
    requireFinite(height, "height");
    return Math.max(
        0f, Math.min(OPENING_RADIUS, Math.max(0f, Math.min(width, height) * OPENING_RADIUS_RATIO)));
  }

  /**
   * 把“圆角面板减圆角开口”写成单条闭合三角形带。
   *
   * <p>外轮廓与开口轮廓使用相同参数点和固定采样表；顶点按外、内交替写入，整圈直接闭合成一条 strip，避免分块填充的 接缝、重复混合或圆角补片方向错误。坐标保持本地 y
   * 向下，由运行时统一翻转到 GL。
   *
   * @return 实际写入的浮点数数量；目标数组不足时抛出异常
   */
  public static int writeRingVertices(
      float outerX,
      float outerY,
      float outerWidth,
      float outerHeight,
      float outerRadius,
      float holeX,
      float holeY,
      float holeWidth,
      float holeHeight,
      float holeRadius,
      float[] target) {
    requireFinite(outerX, "outerX");
    requireFinite(outerY, "outerY");
    requireFinite(outerWidth, "outerWidth");
    requireFinite(outerHeight, "outerHeight");
    requireFinite(outerRadius, "outerRadius");
    requireFinite(holeX, "holeX");
    requireFinite(holeY, "holeY");
    requireFinite(holeWidth, "holeWidth");
    requireFinite(holeHeight, "holeHeight");
    requireFinite(holeRadius, "holeRadius");
    if (outerWidth <= 0f || outerHeight <= 0f || holeWidth <= 0f || holeHeight <= 0f) {
      throw new IllegalArgumentException("ring geometry requires positive dimensions");
    }
    if (target == null || target.length < RING_VERTEX_FLOATS) {
      throw new IllegalArgumentException("ring vertex buffer is too small");
    }
    float safeOuterRadius =
        Math.max(0f, Math.min(outerRadius, Math.min(outerWidth, outerHeight) * 0.5f));
    float safeHoleRadius =
        Math.max(0f, Math.min(holeRadius, Math.min(holeWidth, holeHeight) * 0.5f));
    Writer writer = new Writer(target);
    emitPair(writer, outerX + safeOuterRadius, outerY, holeX + safeHoleRadius, holeY);
    emitPair(
        writer,
        outerX + outerWidth - safeOuterRadius,
        outerY,
        holeX + holeWidth - safeHoleRadius,
        holeY);
    emitQuadrant(
        writer,
        outerX,
        outerY,
        outerWidth,
        outerHeight,
        safeOuterRadius,
        holeX,
        holeY,
        holeWidth,
        holeHeight,
        safeHoleRadius,
        0);
    emitPair(
        writer,
        outerX + outerWidth,
        outerY + outerHeight - safeOuterRadius,
        holeX + holeWidth,
        holeY + holeHeight - safeHoleRadius);
    emitQuadrant(
        writer,
        outerX,
        outerY,
        outerWidth,
        outerHeight,
        safeOuterRadius,
        holeX,
        holeY,
        holeWidth,
        holeHeight,
        safeHoleRadius,
        1);
    emitPair(
        writer,
        outerX + safeOuterRadius,
        outerY + outerHeight,
        holeX + safeHoleRadius,
        holeY + holeHeight);
    emitQuadrant(
        writer,
        outerX,
        outerY,
        outerWidth,
        outerHeight,
        safeOuterRadius,
        holeX,
        holeY,
        holeWidth,
        holeHeight,
        safeHoleRadius,
        2);
    emitPair(writer, outerX, outerY + safeOuterRadius, holeX, holeY + safeHoleRadius);
    emitQuadrant(
        writer,
        outerX,
        outerY,
        outerWidth,
        outerHeight,
        safeOuterRadius,
        holeX,
        holeY,
        holeWidth,
        holeHeight,
        safeHoleRadius,
        3);
    return writer.index;
  }

  private static void emitQuadrant(
      Writer writer,
      float outerX,
      float outerY,
      float outerWidth,
      float outerHeight,
      float outerRadius,
      float holeX,
      float holeY,
      float holeWidth,
      float holeHeight,
      float holeRadius,
      int quadrant) {
    float outerCenterX;
    float outerCenterY;
    float innerCenterX;
    float innerCenterY;
    switch (quadrant) {
      case 0:
        outerCenterX = outerX + outerWidth - outerRadius;
        outerCenterY = outerY + outerRadius;
        innerCenterX = holeX + holeWidth - holeRadius;
        innerCenterY = holeY + holeRadius;
        break;
      case 1:
        outerCenterX = outerX + outerWidth - outerRadius;
        outerCenterY = outerY + outerHeight - outerRadius;
        innerCenterX = holeX + holeWidth - holeRadius;
        innerCenterY = holeY + holeHeight - holeRadius;
        break;
      case 2:
        outerCenterX = outerX + outerRadius;
        outerCenterY = outerY + outerHeight - outerRadius;
        innerCenterX = holeX + holeRadius;
        innerCenterY = holeY + holeHeight - holeRadius;
        break;
      default:
        outerCenterX = outerX + outerRadius;
        outerCenterY = outerY + outerRadius;
        innerCenterX = holeX + holeRadius;
        innerCenterY = holeY + holeRadius;
        break;
    }
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float cosine = RING_COSINE[step];
      float sine = RING_SINE[step];
      float outerPointX;
      float outerPointY;
      float innerPointX;
      float innerPointY;
      switch (quadrant) {
        case 0:
          outerPointX = outerCenterX + sine * outerRadius;
          outerPointY = outerCenterY - cosine * outerRadius;
          innerPointX = innerCenterX + sine * holeRadius;
          innerPointY = innerCenterY - cosine * holeRadius;
          break;
        case 1:
          outerPointX = outerCenterX + cosine * outerRadius;
          outerPointY = outerCenterY + sine * outerRadius;
          innerPointX = innerCenterX + cosine * holeRadius;
          innerPointY = innerCenterY + sine * holeRadius;
          break;
        case 2:
          outerPointX = outerCenterX - sine * outerRadius;
          outerPointY = outerCenterY + cosine * outerRadius;
          innerPointX = innerCenterX - sine * holeRadius;
          innerPointY = innerCenterY + cosine * holeRadius;
          break;
        default:
          outerPointX = outerCenterX - cosine * outerRadius;
          outerPointY = outerCenterY - sine * outerRadius;
          innerPointX = innerCenterX - cosine * holeRadius;
          innerPointY = innerCenterY - sine * holeRadius;
          break;
      }
      writer.outer(outerPointX, outerPointY);
      writer.inner(innerPointX, innerPointY);
    }
  }

  private static void emitPair(
      Writer writer, float outerPointX, float outerPointY, float innerPointX, float innerPointY) {
    writer.outer(outerPointX, outerPointY);
    writer.inner(innerPointX, innerPointY);
  }

  private static final class Writer {
    private final float[] target;
    private int index;

    private Writer(float[] target) {
      this.target = target;
    }

    private void outer(float x, float y) {
      target[index++] = x;
      target[index++] = y;
    }

    private void inner(float x, float y) {
      target[index++] = x;
      target[index++] = y;
    }
  }

  /**
   * 返回给定动画时间对应的呼吸相位（0–1）；时间 0 位于中间亮度，避免默认预览过暗。
   *
   * @param animationTimeNanos 单调动画时钟（纳秒）
   * @return 平滑正弦呼吸相位，范围 {@code [0, 1]}
   */
  public static float breathingPhase(long animationTimeNanos) {
    long remainder = Math.floorMod(animationTimeNanos, BREATH_PERIOD_NANOS);
    double radians = remainder * (Math.PI * 2.0 / (double) BREATH_PERIOD_NANOS);
    return (float) (0.5d + 0.5d * Math.sin(radians));
  }

  /** 返回白色玻璃基底透明度，范围 5%–10%。 */
  public static float glassWhiteAlpha(long animationTimeNanos) {
    return between(
        GLASS_WHITE_MIN_ALPHA, GLASS_WHITE_MAX_ALPHA, breathingPhase(animationTimeNanos));
  }

  /** 返回呼吸高光透明度，范围 0–5%；与白色基底叠加后整体白度保持 5%–15%。 */
  public static float glassSheenAlpha(long animationTimeNanos) {
    return between(0f, GLASS_SHEEN_MAX_ALPHA, breathingPhase(animationTimeNanos));
  }

  /** 返回蓝绿色冷调玻璃染色透明度，范围 1.5%–4.5%。 */
  public static float glassTintAlpha(long animationTimeNanos) {
    return between(GLASS_TINT_MIN_ALPHA, GLASS_TINT_MAX_ALPHA, breathingPhase(animationTimeNanos));
  }

  /** 返回玻璃内缘流光透明度，范围 10%–32%。 */
  public static float glassRimAlpha(long animationTimeNanos) {
    return between(GLASS_RIM_MIN_ALPHA, GLASS_RIM_MAX_ALPHA, breathingPhase(animationTimeNanos));
  }

  private static float between(float minimum, float maximum, float phase) {
    float clamped = Math.max(0f, Math.min(1f, phase));
    return minimum + (maximum - minimum) * clamped;
  }

  private static int writeBand(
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
    target[offset++] = Math.max(0f, Math.min(1f, alpha));
    return offset;
  }

  /**
   * 返回可用区域内、已测量内容底部下方的剩余舷窗。
   *
   * @param areaX 可用区域左边界
   * @param areaY 可用区域上边界
   * @param areaWidth 可用区域宽度
   * @param areaHeight 可用区域高度
   * @param measuredContentBottom 已测量真实内容的底部坐标
   * @return 足够显示时的舷窗边界；空间不足时返回 {@code null}
   */
  public static TradingWorkstationLayoutV1.Bounds remainingBelow(
      float areaX, float areaY, float areaWidth, float areaHeight, float measuredContentBottom) {
    requireFinite(areaX, "areaX");
    requireFinite(areaY, "areaY");
    requireFinite(areaWidth, "areaWidth");
    requireFinite(areaHeight, "areaHeight");
    requireFinite(measuredContentBottom, "measuredContentBottom");
    if (areaWidth <= 0f || areaHeight <= 0f) {
      return null;
    }
    float left = areaX + SIDE_MARGIN;
    float right = areaX + areaWidth - SIDE_MARGIN;
    float availableWidth = right - left;
    float top = measuredContentBottom + CONTENT_GAP;
    float bottom = areaY + areaHeight - BOTTOM_MARGIN;
    float availableHeight = bottom - top;
    if (availableWidth < MIN_VISIBLE_WIDTH || availableHeight < MIN_VISIBLE_HEIGHT) {
      return null;
    }
    // 超宽主页面把舷窗收束为右对齐的局部观察窗；窄侧栏仍使用自身全部可用宽度。
    float width = Math.min(availableWidth, MAX_INLINE_WIDTH);
    float height = Math.min(availableHeight, MAX_INLINE_HEIGHT);
    return TradingWorkstationLayoutV1.Bounds.overlay(
        left + Math.max(0f, availableWidth - width), top, width, height);
  }

  /**
   * 从 ScrollView 的视口尺寸与实际内容高度推导舷窗：内容变多时剩余高度收缩，低于阈值即隐藏。
   *
   * @param viewportX 滚动视口左边界
   * @param viewportY 滚动视口上边界
   * @param viewportWidth 滚动视口宽度
   * @param viewportHeight 滚动视口高度
   * @param contentHeight ScrollView 测得的含上下 padding 的内容总高度
   * @param contentPadding ScrollView 的上下 padding
   * @return 足够显示时的舷窗边界；空间不足或无内容时返回 {@code null}
   */
  public static TradingWorkstationLayoutV1.Bounds remainingInViewport(
      float viewportX,
      float viewportY,
      float viewportWidth,
      float viewportHeight,
      float contentHeight,
      float contentPadding) {
    requireFinite(viewportX, "viewportX");
    requireFinite(viewportY, "viewportY");
    requireFinite(viewportWidth, "viewportWidth");
    requireFinite(viewportHeight, "viewportHeight");
    requireFinite(contentHeight, "contentHeight");
    requireFinite(contentPadding, "contentPadding");
    if (contentHeight < 0f || contentPadding < 0f) {
      throw new IllegalArgumentException("contentHeight and contentPadding must be non-negative");
    }
    if (contentHeight == 0f) {
      return null;
    }
    float measuredContentBottom = viewportY + Math.max(0f, contentHeight - contentPadding * 2f);
    return remainingBelow(
        viewportX, viewportY, viewportWidth, viewportHeight, measuredContentBottom);
  }

  private static void requireFinite(float value, String label) {
    if (!Float.isFinite(value)) {
      throw new IllegalArgumentException(label + " must be finite");
    }
  }
}
