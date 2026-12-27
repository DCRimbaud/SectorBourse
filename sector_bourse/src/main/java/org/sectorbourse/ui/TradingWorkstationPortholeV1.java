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

  /** 舷窗开口圆角半径（逻辑像素）；大圆角使矩形观察窗更接近飞船舷窗。 */
  public static final float OPENING_RADIUS = 64f;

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

  /** 呼吸灯光周期：7.2 秒完成一次从暗到亮再回暗的缓慢过渡。 */
  public static final long BREATH_PERIOD_NANOS = 7_200_000_000L;

  /** 运行时环形面板网格每个圆角的采样步数；固定值保证帧间顶点顺序稳定。 */
  public static final int RING_CORNER_STEPS = 24;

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
        0f, Math.min(OPENING_RADIUS, Math.max(0f, Math.min(width, height) * 0.5f - 2f)));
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
    float width = right - left;
    float top = measuredContentBottom + CONTENT_GAP;
    float bottom = areaY + areaHeight - BOTTOM_MARGIN;
    float height = bottom - top;
    if (width < MIN_VISIBLE_WIDTH || height < MIN_VISIBLE_HEIGHT) {
      return null;
    }
    return TradingWorkstationLayoutV1.Bounds.overlay(left, top, width, height);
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
