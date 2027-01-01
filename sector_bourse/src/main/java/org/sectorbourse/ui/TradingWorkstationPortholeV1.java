/*
 * 职责：按真实内容测量结果计算“飞船舷窗”可用的剩余观察区，不读取业务状态或像素。
 * 输入/输出：可用区域与已测量内容边界输出可绘制舷窗边界；空间不足返回 null。
 * 不变量：舷窗只占据内容外部的共享安全区域，吃满剩余宽高；空间不足时整体隐藏。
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

  /** 呼吸灯光周期：7.2 秒完成一次从暗到亮再回暗的缓慢过渡。 */
  public static final long BREATH_PERIOD_NANOS = 7_200_000_000L;

  /** 运行时环形面板网格每个圆角的采样步数；40 段让 64px 大型舷窗圆弧保持连续。 */
  public static final int RING_CORNER_STEPS = 40;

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

  /**
   * 把“切角外轮廓减圆角内孔”写成单条闭合三角形带。
   *
   * <p>外层四个切角与内层圆角使用相同采样数，逐段交替写入外、内顶点；直线边和斜切边也保持相同的 顶点顺序，因此 GL 只需一次三角形带绘制即可得到无接缝的透明开孔。该原语供嵌有真实舷窗的切角
   * 卡片复用，避免为保留开孔把整块组件退回圆角矩形。
   *
   * @param outerX 外轮廓左边界
   * @param outerY 外轮廓上边界
   * @param outerWidth 外轮廓宽度
   * @param outerHeight 外轮廓高度
   * @param topLeftCut 左上切角
   * @param topRightCut 右上切角
   * @param bottomRightCut 右下切角
   * @param bottomLeftCut 左下切角
   * @param holeX 内孔左边界
   * @param holeY 内孔上边界
   * @param holeWidth 内孔宽度
   * @param holeHeight 内孔高度
   * @param holeRadius 内孔圆角半径
   * @param target 复用的顶点缓冲
   * @return 实际写入的浮点数数量
   */
  public static int writeChamferedRingVertices(
      float outerX,
      float outerY,
      float outerWidth,
      float outerHeight,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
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
    requireFinite(topLeftCut, "topLeftCut");
    requireFinite(topRightCut, "topRightCut");
    requireFinite(bottomRightCut, "bottomRightCut");
    requireFinite(bottomLeftCut, "bottomLeftCut");
    requireFinite(holeX, "holeX");
    requireFinite(holeY, "holeY");
    requireFinite(holeWidth, "holeWidth");
    requireFinite(holeHeight, "holeHeight");
    requireFinite(holeRadius, "holeRadius");
    if (outerWidth <= 0f || outerHeight <= 0f || holeWidth <= 0f || holeHeight <= 0f) {
      throw new IllegalArgumentException("chamfered ring geometry requires positive dimensions");
    }
    if (target == null || target.length < RING_VERTEX_FLOATS) {
      throw new IllegalArgumentException("ring vertex buffer is too small");
    }
    float cutLimit = Math.min(outerWidth, outerHeight) * 0.48f;
    float tl = Math.max(0f, Math.min(topLeftCut, cutLimit));
    float tr = Math.max(0f, Math.min(topRightCut, cutLimit));
    float br = Math.max(0f, Math.min(bottomRightCut, cutLimit));
    float bl = Math.max(0f, Math.min(bottomLeftCut, cutLimit));
    float safeHoleRadius =
        Math.max(0f, Math.min(holeRadius, Math.min(holeWidth, holeHeight) * 0.5f));
    float left = outerX;
    float top = outerY;
    float right = outerX + outerWidth;
    float bottom = outerY + outerHeight;
    Writer writer = new Writer(target);
    emitPair(writer, left + tl, top, holeX + safeHoleRadius, holeY);
    emitPair(writer, right - tr, top, holeX + holeWidth - safeHoleRadius, holeY);
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float ratio = step / (float) RING_CORNER_STEPS;
      emitInnerCorner(
          writer,
          right - tr + tr * ratio,
          top + tr * ratio,
          holeX,
          holeY,
          holeWidth,
          holeHeight,
          safeHoleRadius,
          0,
          step);
    }
    emitPair(writer, right, bottom - br, holeX + holeWidth, holeY + holeHeight - safeHoleRadius);
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float ratio = step / (float) RING_CORNER_STEPS;
      emitInnerCorner(
          writer,
          right - br * ratio,
          bottom - br * (1f - ratio),
          holeX,
          holeY,
          holeWidth,
          holeHeight,
          safeHoleRadius,
          1,
          step);
    }
    emitPair(writer, left + bl, bottom, holeX + safeHoleRadius, holeY + holeHeight);
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float ratio = step / (float) RING_CORNER_STEPS;
      emitInnerCorner(
          writer,
          left + bl * (1f - ratio),
          bottom - bl * ratio,
          holeX,
          holeY,
          holeWidth,
          holeHeight,
          safeHoleRadius,
          2,
          step);
    }
    emitPair(writer, left, top + tl, holeX, holeY + safeHoleRadius);
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float ratio = step / (float) RING_CORNER_STEPS;
      emitInnerCorner(
          writer,
          left + tl * ratio,
          top + tl * (1f - ratio),
          holeX,
          holeY,
          holeWidth,
          holeHeight,
          safeHoleRadius,
          3,
          step);
    }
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
    switch (quadrant) {
      case 0:
        outerCenterX = outerX + outerWidth - outerRadius;
        outerCenterY = outerY + outerRadius;
        break;
      case 1:
        outerCenterX = outerX + outerWidth - outerRadius;
        outerCenterY = outerY + outerHeight - outerRadius;
        break;
      case 2:
        outerCenterX = outerX + outerRadius;
        outerCenterY = outerY + outerHeight - outerRadius;
        break;
      default:
        outerCenterX = outerX + outerRadius;
        outerCenterY = outerY + outerRadius;
        break;
    }
    for (int step = 1; step <= RING_CORNER_STEPS; step++) {
      float cosine = RING_COSINE[step];
      float sine = RING_SINE[step];
      float outerPointX;
      float outerPointY;
      switch (quadrant) {
        case 0:
          outerPointX = outerCenterX + sine * outerRadius;
          outerPointY = outerCenterY - cosine * outerRadius;
          break;
        case 1:
          outerPointX = outerCenterX + cosine * outerRadius;
          outerPointY = outerCenterY + sine * outerRadius;
          break;
        case 2:
          outerPointX = outerCenterX - sine * outerRadius;
          outerPointY = outerCenterY + cosine * outerRadius;
          break;
        default:
          outerPointX = outerCenterX - cosine * outerRadius;
          outerPointY = outerCenterY - sine * outerRadius;
          break;
      }
      emitInnerCorner(
          writer,
          outerPointX,
          outerPointY,
          holeX,
          holeY,
          holeWidth,
          holeHeight,
          holeRadius,
          quadrant,
          step);
    }
  }

  private static void emitInnerCorner(
      Writer writer,
      float outerPointX,
      float outerPointY,
      float holeX,
      float holeY,
      float holeWidth,
      float holeHeight,
      float holeRadius,
      int quadrant,
      int step) {
    float cosine = RING_COSINE[step];
    float sine = RING_SINE[step];
    float innerCenterX;
    float innerCenterY;
    float innerPointX;
    float innerPointY;
    switch (quadrant) {
      case 0:
        innerCenterX = holeX + holeWidth - holeRadius;
        innerCenterY = holeY + holeRadius;
        innerPointX = innerCenterX + sine * holeRadius;
        innerPointY = innerCenterY - cosine * holeRadius;
        break;
      case 1:
        innerCenterX = holeX + holeWidth - holeRadius;
        innerCenterY = holeY + holeHeight - holeRadius;
        innerPointX = innerCenterX + cosine * holeRadius;
        innerPointY = innerCenterY + sine * holeRadius;
        break;
      case 2:
        innerCenterX = holeX + holeRadius;
        innerCenterY = holeY + holeHeight - holeRadius;
        innerPointX = innerCenterX - sine * holeRadius;
        innerPointY = innerCenterY + cosine * holeRadius;
        break;
      default:
        innerCenterX = holeX + holeRadius;
        innerCenterY = holeY + holeRadius;
        innerPointX = innerCenterX - cosine * holeRadius;
        innerPointY = innerCenterY - sine * holeRadius;
        break;
    }
    writer.outer(outerPointX, outerPointY);
    writer.inner(innerPointX, innerPointY);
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
    // 所有宿主都使用同一规则：已测量内容占据真实高度，剩余的安全区域就是观察窗。
    // 这里不再额外限制宽度或高度，否则内容稀少时会在窗框下方留下一条无意义的大空白；
    // 左右和底部仍保留共享安全边距，避免窗框贴住宿主边缘或侵入滚动条与 GL 底边填充带。
    return TradingWorkstationLayoutV1.Bounds.overlay(left, top, availableWidth, availableHeight);
  }

  /**
   * 返回可用区域内、已测量内容右侧的剩余舷窗。
   *
   * <p>行业热力图改为正方形后不再向纵向滚动堆叠，而是占据主内容区左侧的正方形； 右侧剩余条带通过本方法换算成唯一观察窗。左边界只留 {@link #CONTENT_GAP}，因为正方形
   * 自身已与面板左/上边缘保持安全距离；右侧与底部分别沿用 {@link #SIDE_MARGIN}、 {@link #BOTTOM_MARGIN}，避免窗框贴住宿主边缘或侵入底层 GL
   * 填充带。空间不足时返回 {@code null}，宿主必须整体隐藏舷窗而不是压扁成细条。
   *
   * @param areaX 可用区域左边界
   * @param areaY 可用区域上边界
   * @param areaWidth 可用区域宽度
   * @param areaHeight 可用区域高度
   * @param measuredContentRight 已测量真实内容的右边界
   * @return 足够显示时的舷窗边界；空间不足时返回 {@code null}
   */
  public static TradingWorkstationLayoutV1.Bounds remainingBeside(
      float areaX, float areaY, float areaWidth, float areaHeight, float measuredContentRight) {
    requireFinite(areaX, "areaX");
    requireFinite(areaY, "areaY");
    requireFinite(areaWidth, "areaWidth");
    requireFinite(areaHeight, "areaHeight");
    requireFinite(measuredContentRight, "measuredContentRight");
    if (areaWidth <= 0f || areaHeight <= 0f) {
      return null;
    }
    float left = measuredContentRight + CONTENT_GAP;
    float right = areaX + areaWidth - SIDE_MARGIN;
    float top = areaY + CONTENT_GAP;
    float bottom = areaY + areaHeight - BOTTOM_MARGIN;
    float availableWidth = right - left;
    float availableHeight = bottom - top;
    if (availableWidth < MIN_VISIBLE_WIDTH || availableHeight < MIN_VISIBLE_HEIGHT) {
      return null;
    }
    return TradingWorkstationLayoutV1.Bounds.overlay(left, top, availableWidth, availableHeight);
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
