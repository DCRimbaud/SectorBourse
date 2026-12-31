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

  /** 极小玻璃染色透明度下限，只用于让透明玻璃有轻微材质感，不整块遮住窗外画面。 */
  public static final float GLASS_TINT_MIN_ALPHA = 0.010f;

  /** 玻璃染色透明度上限；光感主要由局部内缘折光和移动高光承担。 */
  public static final float GLASS_TINT_MAX_ALPHA = 0.028f;

  /** 玻璃内缘流光透明度下限。 */
  public static final float GLASS_RIM_MIN_ALPHA = 0.10f;

  /** 玻璃内缘流光透明度上限。 */
  public static final float GLASS_RIM_MAX_ALPHA = 0.32f;

  /** 默认玻璃冷色染色（蓝绿），只提供极薄材质底色，不替代透明星图主体。 */
  public static final int GLASS_TINT_RGB = 0x62bfca;

  /** 观景台状态条展示的玻璃反光强度；预览与运行时共用同一显示值，避免两套文案漂移。 */
  public static final int DISPLAY_GLASS_REFLECTION_PERCENT =
      PortholeVisualSettingsV1.DEFAULT_GLASS_REFLECTION_PERCENT;

  /** 呼吸灯光周期：7.2 秒完成一次从暗到亮再回暗的缓慢过渡。 */
  public static final long BREATH_PERIOD_NANOS = 7_200_000_000L;

  /** 运行时环形面板网格每个圆角的采样步数；40 段让 64px 大型舷窗圆弧保持连续。 */
  public static final int RING_CORNER_STEPS = 40;

  /** 每枚玻璃反光写入圆心 X/Y、长半轴、短半轴、倾角、峰值透明度六个浮点数。 */
  public static final int GLASS_REFLECTION_STRIDE = 6;

  /** 玻璃内最多同时存在两枚错相椭圆反光：一枚宽环境光、一枚细高光。 */
  public static final int MAX_GLASS_REFLECTION_BANDS = 2;

  /** 单枚反光核心最大峰值透明度；渲染器向外拆成四层低透明度椭圆柔边。 */
  public static final float GLASS_REFLECTION_MAX_ALPHA = 0.16f;

  /** 调用方为舷窗椭圆反光准备的最小浮点缓冲长度。 */
  public static final int GLASS_REFLECTION_FLOAT_COUNT =
      GLASS_REFLECTION_STRIDE * MAX_GLASS_REFLECTION_BANDS;

  /** 玻璃流光扫过一次的周期。 */
  public static final long GLASS_FLOW_PERIOD_NANOS = 5_600_000_000L;

  /** 单枚椭圆反光轮廓的采样段数；固定 16 段兼顾平滑与固定顶点预算。 */
  public static final int GLASS_GLINT_SEGMENTS = 16;

  /** 单层椭圆反光三角扇所需的本地浮点数量：中心点加含重复首尾点的闭合轮廓。 */
  public static final int GLASS_GLINT_VERTEX_FLOATS = (GLASS_GLINT_SEGMENTS + 2) * 2;

  /** 每枚反光叠加四层同心椭圆形成软边；越靠内越亮，禁止画成硬边贴纸。 */
  public static final int GLASS_GLINT_LAYERS = 4;

  /** 玻璃内缘由内到表的局部折光层数；只贴边存在，不覆盖整块开口中心。 */
  public static final int GLASS_EDGE_GLOW_LAYERS = 5;

  /** 内容下方嵌入式舷窗的最大宽度；超宽页面右对齐收束，不能再次吞掉主内容区域。 */
  public static final float MAX_INLINE_WIDTH = 720f;

  /** 内容下方嵌入式舷窗的最大高度；主页面与侧栏共用这一上限。 */
  public static final float MAX_INLINE_HEIGHT = 190f;

  /** 环形面板单帧最多写入的浮点数（xy 交错、外/内顶点成对）。 */
  public static final int RING_VERTEX_FLOATS = 4 * (4 * RING_CORNER_STEPS + 5);

  private static final float[] RING_COSINE = new float[RING_CORNER_STEPS + 1];
  private static final float[] RING_SINE = new float[RING_CORNER_STEPS + 1];
  private static final float[] GLINT_UNIT_COSINE = new float[GLASS_GLINT_SEGMENTS + 1];
  private static final float[] GLINT_UNIT_SINE = new float[GLASS_GLINT_SEGMENTS + 1];

  static {
    double stepAngle = Math.PI * 0.5d / RING_CORNER_STEPS;
    for (int step = 0; step <= RING_CORNER_STEPS; step++) {
      double angle = stepAngle * step;
      RING_COSINE[step] = (float) Math.cos(angle);
      RING_SINE[step] = (float) Math.sin(angle);
    }
    double glintStep = Math.PI * 2d / GLASS_GLINT_SEGMENTS;
    for (int step = 0; step <= GLASS_GLINT_SEGMENTS; step++) {
      double angle = glintStep * (step % GLASS_GLINT_SEGMENTS);
      GLINT_UNIT_COSINE[step] = (float) Math.cos(angle);
      GLINT_UNIT_SINE[step] = (float) Math.sin(angle);
    }
  }

  private TradingWorkstationPortholeV1() {}

  /**
   * 计算玻璃上缓慢漂移的两枚斜向椭圆反光。
   *
   * <p>反光只在自己椭圆覆盖的局部出现，不向整个舷窗铺白光或染色滤镜。每枚输出圆心、长短半轴、 倾角和峰值透明度；运行时 GL 与 Java2D 再用同一组四层同心椭圆铺成软边，避免硬边白条，
   * 也避免“整块玻璃加一层膜”的观感。
   */
  public static int writeGlassReflectionGlints(
      float x, float y, float width, float height, float[] target) {
    return writeGlassReflectionGlints(x, y, width, height, 0L, target);
  }

  /** 生成当前时刻的两枚玻璃反光；主反光提供宽环境折射，细高光提供锐一点的中心亮斑。 */
  public static int writeGlassReflectionGlints(
      float x, float y, float width, float height, long animationTimeNanos, float[] target) {
    requireFinite(x, "x");
    requireFinite(y, "y");
    requireFinite(width, "width");
    requireFinite(height, "height");
    if (target == null || target.length < GLASS_REFLECTION_FLOAT_COUNT) {
      throw new IllegalArgumentException("glass reflection target must hold two glints");
    }
    if (width <= 96f || height <= 64f) {
      return 0;
    }
    float radius = openingRadius(width, height);
    float left = x + radius + 14f;
    float right = x + width - radius - 14f;
    float top = y + 12f;
    float bottom = y + height - 12f;
    if (right - left < 72f || bottom - top < 36f) {
      return 0;
    }
    int offset = 0;
    long wrapped = Math.floorMod(animationTimeNanos, GLASS_FLOW_PERIOD_NANOS);
    float phase = wrapped / (float) GLASS_FLOW_PERIOD_NANOS;
    offset =
        writeGlint(
            target,
            offset,
            phase,
            0.00f,
            0.065f,
            Math.min(132f, Math.min(width * 0.11f, height * 0.46f)),
            Math.min(34f, Math.min(height * 0.105f, width * 0.036f)),
            0.48f,
            left,
            right,
            top,
            bottom);
    offset =
        writeGlint(
            target,
            offset,
            phase,
            0.43f,
            0.115f,
            Math.min(64f, Math.min(width * 0.055f, height * 0.24f)),
            Math.min(12f, Math.min(height * 0.04f, width * 0.013f)),
            0.66f,
            left,
            right,
            top,
            bottom);
    return offset / GLASS_REFLECTION_STRIDE;
  }

  /**
   * 返回椭圆反光某一层的缩放比例与透明度系数。
   *
   * <p>四层共享同一中心，越靠内越小、越亮；浅深主题与所有预览都读取同一组系数， 避免某条路径单独把光斑画成硬边。
   */
  public static float glassGlintLayerScale(int layer) {
    requireGlintLayer(layer);
    switch (layer) {
      case 0:
        return 1.00f;
      case 1:
        return 0.74f;
      case 2:
        return 0.48f;
      default:
        return 0.24f;
    }
  }

  /** 返回椭圆反光某一层的透明度系数；外层淡而宽，内层亮而小。 */
  public static float glassGlintLayerAlphaFactor(int layer) {
    requireGlintLayer(layer);
    switch (layer) {
      case 0:
        return 0.20f;
      case 1:
        return 0.36f;
      case 2:
        return 0.62f;
      default:
        return 0.88f;
    }
  }

  /** 外层两层用环境冷光，内层两层用更亮的反光核心；渲染器据同一规则选色。 */
  public static boolean glassGlintLayerUsesCore(int layer) {
    requireGlintLayer(layer);
    return layer >= 2;
  }

  /**
   * 把一层椭圆反光写成三角形扇顶点。
   *
   * <p>第 0 个点为椭圆中心，之后是已按倾角旋转的闭合轮廓点；运行时可一次性提交三角扇， 预览可按同一组轮廓构造 `Path2D`，从而保证两种后端共享完全相同的几何。
   */
  public static int writeGlassGlintLayerVertices(
      float centerX,
      float centerY,
      float halfLength,
      float halfWidth,
      float angleRadians,
      int layer,
      float[] target) {
    requireFinite(centerX, "centerX");
    requireFinite(centerY, "centerY");
    requireFinite(halfLength, "halfLength");
    requireFinite(halfWidth, "halfWidth");
    requireFinite(angleRadians, "angleRadians");
    requireGlintLayer(layer);
    if (!(halfLength > 0f) || !(halfWidth > 0f)) {
      throw new IllegalArgumentException("glint half axes must be positive");
    }
    if (target == null || target.length < GLASS_GLINT_VERTEX_FLOATS) {
      throw new IllegalArgumentException("glint vertex target is too small");
    }
    float scale = glassGlintLayerScale(layer);
    float axisCosine = (float) Math.cos(angleRadians);
    float axisSine = (float) Math.sin(angleRadians);
    // 内层沿长轴略微向前收，让软边不是完全机械的同心跳圈，仍保持完全确定的几何。
    float innerShift = halfLength * (1f - scale) * 0.055f;
    float layerCenterX = centerX + axisCosine * innerShift;
    float layerCenterY = centerY + axisSine * innerShift;
    float scaledLength = halfLength * scale;
    float scaledWidth = halfWidth * scale;
    int index = 0;
    target[index++] = layerCenterX;
    target[index++] = layerCenterY;
    for (int step = 0; step <= GLASS_GLINT_SEGMENTS; step++) {
      float localX = GLINT_UNIT_COSINE[step] * scaledLength;
      float localY = GLINT_UNIT_SINE[step] * scaledWidth;
      target[index++] = layerCenterX + localX * axisCosine - localY * axisSine;
      target[index++] = layerCenterY + localX * axisSine + localY * axisCosine;
    }
    return index;
  }

  /**
   * 返回玻璃内缘折光某一层相对开口边缘的内缩距离。
   *
   * <p>最外层最多深入 28px，按短边缩放后小舷窗不会出现夸张的大暗角；每层从开口边缘向内 铺到对应内缩距离，重叠后形成由边缘向中心衰减的局部光带，中心区域保持完全通透。
   */
  public static float glassEdgeGlowInset(int layer, float width, float height) {
    requireEdgeGlowLayer(layer);
    requireFinite(width, "width");
    requireFinite(height, "height");
    if (width <= 0f || height <= 0f) {
      return 0f;
    }
    float shortSide = Math.min(width, height);
    float deepest = Math.min(28f, Math.max(4f, shortSide * 0.085f));
    switch (layer) {
      case 0:
        return deepest;
      case 1:
        return deepest * 0.70f;
      case 2:
        return deepest * 0.45f;
      case 3:
        return deepest * 0.25f;
      default:
        return deepest * 0.10f;
    }
  }

  /** 返回内缘折光某一层的透明度；随玻璃呼吸变化，最贴边一层最亮。 */
  public static float glassEdgeGlowAlpha(int layer, long animationTimeNanos) {
    requireEdgeGlowLayer(layer);
    float factor;
    switch (layer) {
      case 0:
        factor = 0.08f;
        break;
      case 1:
        factor = 0.11f;
        break;
      case 2:
        factor = 0.14f;
        break;
      case 3:
        factor = 0.17f;
        break;
      default:
        factor = 0.22f;
        break;
    }
    return glassRimAlpha(animationTimeNanos) * factor;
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

  /** 返回玻璃染色透明度，范围 1.0%–2.8%；只保留材质底色，不再叠加整块白色滤镜。 */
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

  private static int writeGlint(
      float[] target,
      int offset,
      float phase,
      float phaseOffset,
      float peakAlpha,
      float halfLength,
      float halfWidth,
      float angleRadians,
      float left,
      float right,
      float top,
      float bottom) {
    float shifted = phase + phaseOffset;
    shifted -= (float) Math.floor(shifted);
    float envelope = Math.max(0f, (float) Math.sin(Math.PI * shifted));
    float safeLength = Math.max(8f, halfLength);
    float safeWidth = Math.max(3f, halfWidth);
    float axisCosine = (float) Math.cos(angleRadians);
    float axisSine = (float) Math.sin(angleRadians);
    // 旋转椭圆的轴对齐包围盒半宽/半高；用包围盒夹住圆心，保证光斑不会越过玻璃安全区。
    float extentX =
        (float)
            Math.sqrt(
                safeLength * axisCosine * safeLength * axisCosine
                    + safeWidth * axisSine * safeWidth * axisSine);
    float extentY =
        (float)
            Math.sqrt(
                safeLength * axisSine * safeLength * axisSine
                    + safeWidth * axisCosine * safeWidth * axisCosine);
    float minCenterX = left + extentX;
    float maxCenterX = Math.max(minCenterX, right - extentX);
    float minCenterY = top + extentY;
    float maxCenterY = Math.max(minCenterY, bottom - extentY);
    float horizontal = 0.08f + 0.84f * shifted;
    float verticalWave =
        0.54f
            - 0.24f * (float) Math.sin(Math.PI * shifted)
            + 0.08f * (float) Math.sin(Math.PI * 2d * shifted + 0.65f);
    float vertical = Math.max(0f, Math.min(1f, verticalWave));
    float centerX = minCenterX + (maxCenterX - minCenterX) * horizontal;
    float centerY = minCenterY + (maxCenterY - minCenterY) * vertical;
    target[offset++] = centerX;
    target[offset++] = centerY;
    target[offset++] = safeLength;
    target[offset++] = safeWidth;
    target[offset++] = angleRadians;
    target[offset++] = Math.max(0f, Math.min(1f, peakAlpha * envelope));
    return offset;
  }

  private static void requireGlintLayer(int layer) {
    if (layer < 0 || layer >= GLASS_GLINT_LAYERS) {
      throw new IllegalArgumentException("glint layer out of range: " + layer);
    }
  }

  private static void requireEdgeGlowLayer(int layer) {
    if (layer < 0 || layer >= GLASS_EDGE_GLOW_LAYERS) {
      throw new IllegalArgumentException("edge glow layer out of range: " + layer);
    }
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
