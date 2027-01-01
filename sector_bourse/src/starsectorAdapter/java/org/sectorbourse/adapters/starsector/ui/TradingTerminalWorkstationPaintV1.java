/*
 * 职责：执行 Starsector CustomPanel/OpenGL 背景、边框、图表和 retained 渲染上下文绘制。
 * 边界：不解释交易规则；布局几何和内容均来自父层，失败只影响当前 UI 生命周期。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import java.awt.Color;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ChartMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanTriggerBasis;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketHeatmapScope;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.OrderFilter;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorChamferCoverageV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.PortholeVisualSettingsV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.TradingWorkstationScissorV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkspaceId;

abstract class TradingTerminalWorkstationPaintV1 extends TradingTerminalWorkstationLayoutV1 {
  // 圆角分段按半径自适应并有界预计算；上限 36 段可消除高半径面板的折线感且保持顶点预算固定。
  private static final int MAX_ROUNDED_ARC_STEPS = 36;
  private static final ArcUnit[] ARC_UNITS = buildArcUnits();
  private final float[] portholeRingVertices =
      new float[TradingWorkstationPortholeV1.RING_VERTEX_FLOATS];
  private final float[] armorPolygonScratch = new float[16];
  private final float[] armorBevelScratch =
      new float[TradingWorkstationChromeV1.ARMOR_BEVEL_FLOAT_COUNT];
  // 最多四个主内容开口加右侧检查器与左栏开口，共六个；边界数组保留起止双端点。
  private static final int MAX_CHASSIS_HOLES = 6;
  private final float[] chassisBoundaries = new float[2 + MAX_CHASSIS_HOLES * 2];
  private final UiRect[] chassisHoles = new UiRect[MAX_CHASSIS_HOLES];
  private final int[] chassisActiveHoles = new int[MAX_CHASSIS_HOLES];
  private StarsectorUiRenderContext retainedRenderContext;

  void drawWorkstationPanelOutline(TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    // 一级面板的完整厚度带已经在 drawRoundedBounds 中一次画入；这里不再补两道同粗圆角线，
    // 否则外框重新变成双层纸片观感。方法保留为空壳入口，供布局证明面板外框路径已被调用。
  }

  /**
   * 绘制实心深石墨外壳，并在舷窗区域保留真实透明洞。
   *
   * <p>壳体先用 scissor 按舷窗包围盒划分出最多 7 条纵向带，每条带再按 x 区间跳过洞口； 洞外矩形统一写入同一个凸八边形三角扇。边框只落在外沿，不经过洞内；不创建临时集合。
   */
  void drawWorkstationChassis(
      float alpha, UiRect[] chartHoles, int chartHoleCount, UiRect inspectorHole, UiRect railHole) {
    float strength = clamp01(alpha);
    if (!(strength > 0f) || workstationLayout == null || workstationPosition == null) {
      return;
    }
    float width = Math.max(1f, workstationLayout.header().width());
    float height = Math.max(1f, workstationLayout.windowHeight());
    int holeCount = 0;
    if (chartHoles != null) {
      int boundedCount = Math.min(workstationPortholes.length, Math.max(0, chartHoleCount));
      for (int index = 0; index < boundedCount && holeCount < MAX_CHASSIS_HOLES; index++) {
        UiRect chartHole = chartHoles[index];
        if (isChassisHole(chartHole, width, height)) {
          chassisHoles[holeCount++] = chartHole;
        }
      }
    }
    if (holeCount < MAX_CHASSIS_HOLES && isChassisHole(inspectorHole, width, height)) {
      chassisHoles[holeCount++] = inspectorHole;
    }
    if (holeCount < MAX_CHASSIS_HOLES && isChassisHole(railHole, width, height)) {
      chassisHoles[holeCount++] = railHole;
    }
    buildArmorPolygon(
        armorPolygonScratch,
        0.5f,
        0.5f,
        Math.max(1f, width - 1f),
        Math.max(1f, height - 1f),
        TradingWorkstationChromeV1.SHELL_LARGE_CUT,
        TradingWorkstationChromeV1.SHELL_SMALL_CUT,
        TradingWorkstationChromeV1.SHELL_LARGE_CUT,
        TradingWorkstationChromeV1.SHELL_SMALL_CUT);
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT
            | GL11.GL_CURRENT_BIT
            | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_LINE_BIT
            | GL11.GL_SCISSOR_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glDisable(GL11.GL_DEPTH_TEST);
      GL11.glDisable(GL11.GL_STENCIL_TEST);
      GL11.glDisable(GL11.GL_ALPHA_TEST);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      if (holeCount == 0) {
        drawScratchPolygonFill(WORKSTATION_SHELL_CHASSIS, strength);
      } else {
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        // scissor 直接作用于 framebuffer 像素而不经过 GL 投影缩放；只在这里读取一次宿主缩放，
        // 避免每个分带都查询配置，也防止 4K/高 DPI 下把逻辑坐标误当物理像素导致挖孔错位。
        fillChassisOutsideHoles(
            holeCount,
            width,
            height,
            strength,
            framebufferScaleMult(),
            Math.max(1, Display.getWidth()),
            Math.max(1, Display.getHeight()));
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
      }
      GL11.glEnable(GL11.GL_LINE_SMOOTH);
      GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
      drawScratchPolygonOutline(WORKSTATION_SHELL_GLOW, strength * 0.22f, 4f);
      drawScratchPolygonOutline(WORKSTATION_SHELL_LIGHT, strength * 0.96f, 1.25f);
    } finally {
      GL11.glPopAttrib();
    }
  }

  /** 绘制命令栏复合装甲、深色衬底、冰蓝迎光边和内侧厚度线。 */
  void drawArmorPanel(float x, float y, float width, float height, Color fill, float alpha) {
    float strength = clamp01(alpha);
    if (!(strength > 0f) || width <= 0f || height <= 0f || workstationPosition == null) {
      return;
    }
    float shortSide = Math.min(width, height);
    float largeCut =
        Math.max(
            3f, Math.min(TradingWorkstationChromeV1.HEADER_ARMOR_LARGE_CUT, shortSide * 0.11f));
    float smallCut =
        Math.max(
            1f, Math.min(TradingWorkstationChromeV1.HEADER_ARMOR_SMALL_CUT, shortSide * 0.035f));
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_COLOR_BUFFER_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glDisable(GL11.GL_DEPTH_TEST);
      GL11.glDisable(GL11.GL_STENCIL_TEST);
      GL11.glDisable(GL11.GL_ALPHA_TEST);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      if (!drawArmorCoverageFill(
          x + 1.2f,
          y + 2.4f,
          width,
          height,
          smallCut,
          largeCut,
          smallCut,
          largeCut,
          WORKSTATION_SHELL_CHASSIS,
          strength * TradingWorkstationChromeV1.HEADER_ARMOR_SHADOW_ALPHA)) {
        buildArmorPolygon(
            armorPolygonScratch,
            x + 1.2f,
            y + 2.4f,
            width,
            height,
            smallCut,
            largeCut,
            smallCut,
            largeCut);
        drawScratchPolygonFill(
            WORKSTATION_SHELL_CHASSIS,
            strength * TradingWorkstationChromeV1.HEADER_ARMOR_SHADOW_ALPHA);
      }

      if (!drawArmorCoverageFill(
          x,
          y,
          width,
          height,
          largeCut,
          smallCut,
          largeCut,
          smallCut,
          WORKSTATION_ARMOR_RIM,
          strength)) {
        buildArmorPolygon(
            armorPolygonScratch, x, y, width, height, largeCut, smallCut, largeCut, smallCut);
        drawScratchPolygonFill(WORKSTATION_ARMOR_RIM, strength);
      }
      drawScratchPolygonOutline(
          WORKSTATION_SHELL_EDGE,
          strength * TradingWorkstationChromeV1.HEADER_ARMOR_OUTER_EDGE_ALPHA,
          1.2f);

      float inset = 2.4f;
      float faceWidth = Math.max(1f, width - inset * 2f);
      float faceHeight = Math.max(1f, height - inset * 2f);
      float faceLarge = Math.max(1f, largeCut - 1f);
      float faceSmall = Math.max(0.8f, smallCut - 0.6f);
      if (!drawArmorCoverageFill(
          x + inset,
          y + inset,
          faceWidth,
          faceHeight,
          faceLarge,
          faceSmall,
          faceLarge,
          faceSmall,
          fill,
          strength)) {
        buildArmorPolygon(
            armorPolygonScratch,
            x + inset,
            y + inset,
            faceWidth,
            faceHeight,
            faceLarge,
            faceSmall,
            faceLarge,
            faceSmall);
        drawScratchPolygonFill(fill, strength);
      }
      drawScratchPolygonOutline(
          WORKSTATION_EDGE, strength * TradingWorkstationChromeV1.HEADER_ARMOR_FACE_EDGE_ALPHA, 1f);

      int bevelSegments =
          TradingWorkstationChromeV1.writeArmorBevel(
              armorBevelScratch, x, y, width, height, largeCut, smallCut);
      for (int segment = 0; segment < bevelSegments; segment++) {
        int offset = segment * TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE;
        int layer =
            Math.round(armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_LAYER]);
        drawLocalLine(
            armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_X1],
            armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_Y1],
            armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_X2],
            armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_Y2],
            armorBevelColor(layer),
            strength * armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_ALPHA],
            armorBevelScratch[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_WIDTH]);
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  /** 把共享倒角层序号映射到实机缓存颜色；未知序号退化为普通边线色，避免运行时抛错中断整帧。 */
  private static Color armorBevelColor(int layer) {
    switch (layer) {
      case 0:
        return WORKSTATION_ARMOR_HALO_OUTER;
      case 1:
        return WORKSTATION_ARMOR_HALO_INNER;
      case 2:
        return WORKSTATION_ARMOR_LIGHT;
      case 3:
        return WORKSTATION_ARMOR_HIGHLIGHT;
      case 4:
        return WORKSTATION_ARMOR_SHADE;
      default:
        return WORKSTATION_EDGE;
    }
  }

  private static boolean isChassisHole(UiRect hole, float width, float height) {
    return hole != null
        && hole.isPositive()
        && hole.x() >= 0f
        && hole.y() >= 0f
        && hole.right() <= width
        && hole.bottom() <= height;
  }

  private void fillChassisOutsideHoles(
      int holeCount,
      float width,
      float height,
      float strength,
      float framebufferScale,
      int displayWidth,
      int displayHeight) {
    int boundaryCount = 0;
    chassisBoundaries[boundaryCount++] = 0f;
    chassisBoundaries[boundaryCount++] = height;
    for (int index = 0; index < holeCount; index++) {
      UiRect hole = chassisHoles[index];
      chassisBoundaries[boundaryCount++] = clamp(hole.y(), 0f, height);
      chassisBoundaries[boundaryCount++] = clamp(hole.bottom(), 0f, height);
    }
    for (int index = 1; index < boundaryCount; index++) {
      float value = chassisBoundaries[index];
      int cursor = index - 1;
      while (cursor >= 0 && chassisBoundaries[cursor] > value) {
        chassisBoundaries[cursor + 1] = chassisBoundaries[cursor];
        cursor--;
      }
      chassisBoundaries[cursor + 1] = value;
    }
    for (int band = 0; band < boundaryCount; band++) {
      if (band > 0 && Math.abs(chassisBoundaries[band] - chassisBoundaries[band - 1]) < 0.05f) {
        continue;
      }
      if (band + 1 >= boundaryCount) {
        continue;
      }
      float y0 = chassisBoundaries[band];
      float y1 = chassisBoundaries[band + 1];
      if (y1 - y0 < 0.05f) {
        continue;
      }
      int activeCount = 0;
      for (int holeIndex = 0; holeIndex < holeCount; holeIndex++) {
        UiRect hole = chassisHoles[holeIndex];
        if (hole.y() >= y1 - 0.05f || hole.bottom() <= y0 + 0.05f) {
          continue;
        }
        int insert = activeCount;
        while (insert > 0 && chassisHoles[chassisActiveHoles[insert - 1]].x() > hole.x()) {
          chassisActiveHoles[insert] = chassisActiveHoles[insert - 1];
          insert--;
        }
        chassisActiveHoles[insert] = holeIndex;
        activeCount++;
      }
      float cursorX = 0f;
      for (int active = 0; active < activeCount; active++) {
        UiRect hole = chassisHoles[chassisActiveHoles[active]];
        float holeLeft = clamp(hole.x(), 0f, width);
        float holeRight = clamp(hole.right(), 0f, width);
        if (holeLeft > cursorX + 0.05f) {
          drawChassisClipRect(
              cursorX, y0, holeLeft, y1, strength, framebufferScale, displayWidth, displayHeight);
        }
        cursorX = Math.max(cursorX, holeRight);
      }
      if (cursorX < width - 0.05f) {
        drawChassisClipRect(
            cursorX, y0, width, y1, strength, framebufferScale, displayWidth, displayHeight);
      }
    }
  }

  private void drawChassisClipRect(
      float x0,
      float y0,
      float x1,
      float y1,
      float strength,
      float framebufferScale,
      int displayWidth,
      int displayHeight) {
    TradingWorkstationScissorV1 scissor =
        TradingWorkstationScissorV1.fromLocalRect(
            workstationPosition.getX(),
            workstationPosition.getY() + workstationPosition.getHeight(),
            workstationScale,
            x0,
            y0,
            x1,
            y1,
            framebufferScale,
            displayWidth,
            displayHeight);
    if (!scissor.isPositive()) {
      return;
    }
    GL11.glScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
    drawScratchPolygonFill(WORKSTATION_SHELL_CHASSIS, strength);
  }

  /** 读取宿主 framebuffer 缩放；宿主不可用时回退到 1，保持整帧失败边界内可预测。 */
  private static float framebufferScaleMult() {
    try {
      float value = Global.getSettings().getScreenScaleMult();
      return Float.isFinite(value) && value > 0f ? value : 1f;
    } catch (RuntimeException | LinkageError ignored) {
      return 1f;
    }
  }

  /**
   * 把局部坐标的凸八边形装甲轮廓写入复用缓冲。
   *
   * <p>四个切角按 左上/右上/右下/左下 传入，y 轴向下；写入时转换成 GL 屏幕左下原点。
   */
  private void buildArmorPolygon(
      float[] output,
      float x,
      float y,
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft) {
    float screenLeft = workstationPosition.getX();
    float screenTop = workstationPosition.getY() + workstationPosition.getHeight();
    if (!TradingWorkstationChromeV1.writeArmorPolygon(
        output, x, y, width, height, topLeft, topRight, bottomRight, bottomLeft)) {
      // 缓冲区保留上一次轮廓时绝不能继续绘制；清成退化顶点，避免坏输入生成残留装甲。
      for (int index = 0; index < output.length; index++) {
        output[index] = 0f;
      }
      return;
    }
    for (int index = 0; index < TradingWorkstationChromeV1.ARMOR_POLYGON_FLOAT_COUNT; index += 2) {
      float localX = output[index];
      float localY = output[index + 1];
      output[index] = screenLeft + scaled(localX);
      output[index + 1] = screenTop - scaled(localY);
    }
  }

  private static void drawScratchPolygonFill(float[] polygon, Color color, float strength) {
    setFillColor(color, strength);
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    for (int index = 0; index < polygon.length; index += 2) {
      GL11.glVertex2f(polygon[index], polygon[index + 1]);
    }
    // 复用缓冲保存的是开放轮廓；三角扇不会自动把末点接回首点，
    // 不重复首顶点就会在每块装甲面板上缺失一枚从左上角指向中心的三角面。
    GL11.glVertex2f(polygon[0], polygon[1]);
    GL11.glEnd();
  }

  private void drawScratchPolygonFill(Color color, float strength) {
    drawScratchPolygonFill(armorPolygonScratch, color, strength);
  }

  /**
   * 用共享覆盖率原语绘制工作台旧壳体的一层等透明度切角装甲。
   *
   * <p>工作台主面板和命令栏比 retained 卡片更早创建，之前仍直接提交硬三角扇，因此即使卡片和 按钮已加覆盖率羽化，玩家放大面板外沿仍会看到 45° 阶梯。这里把局部逻辑坐标缩放后交给
   * {@link StarsectorChamferCoverageV1}，与 retained 组件共用同一物理像素带宽；几何退化时返回 {@code false}
   * 且不提交顶点，调用方继续走原有硬边路径，保持极小面板的绘制行为。颜色通道沿用 旧后端忽略 {@code Color} 自身 alpha 的约定，只由调用方 {@code strength}
   * 决定整体透明度。
   */
  private boolean drawArmorCoverageFill(
      float x,
      float y,
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      Color color,
      float strength) {
    if (workstationPosition == null
        || color == null
        || !(width > 0f)
        || !(height > 0f)
        || !(strength > 0f)) {
      return false;
    }
    float originX = workstationPosition.getX();
    float originTop = workstationPosition.getY() + workstationPosition.getHeight();
    float left = scaled(x);
    float top = scaled(y);
    float feather = StarsectorChamferCoverageV1.featherWidthForScale(framebufferScaleMult());
    return StarsectorChamferCoverageV1.fillUniform(
        originX,
        originTop,
        left,
        top,
        left + scaled(width),
        top + scaled(height),
        scaled(topLeft),
        scaled(topRight),
        scaled(bottomRight),
        scaled(bottomLeft),
        feather,
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        clamp01(strength));
  }

  /**
   * 用共享覆盖率原语绘制工作台面板主体的纵向透明渐变层。
   *
   * <p>旧渐变面从顶边 {@code topAlpha} 线性衰减到底边 {@code bottomAlpha}；覆盖率带内沿按同一 高度公式取颜色透明度，外沿保持
   * 0，否则斜切边会出现一条不随渐变变暗的亮线。失败语义与 {@link #drawArmorCoverageFill} 相同。
   */
  private boolean drawArmorCoverageGradient(
      float x,
      float y,
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      Color color,
      float topAlpha,
      float bottomAlpha) {
    if (workstationPosition == null
        || color == null
        || !(width > 0f)
        || !(height > 0f)
        || !(topAlpha > 0f)
        || !(bottomAlpha > 0f)) {
      return false;
    }
    float originX = workstationPosition.getX();
    float originTop = workstationPosition.getY() + workstationPosition.getHeight();
    float left = scaled(x);
    float top = scaled(y);
    float feather = StarsectorChamferCoverageV1.featherWidthForScale(framebufferScaleMult());
    return StarsectorChamferCoverageV1.fillVerticalGradient(
        originX,
        originTop,
        left,
        top,
        left + scaled(width),
        top + scaled(height),
        scaled(topLeft),
        scaled(topRight),
        scaled(bottomRight),
        scaled(bottomLeft),
        feather,
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        clamp01(topAlpha),
        clamp01(bottomAlpha));
  }

  private void drawScratchPolygonOutline(
      float[] polygon, Color color, float strength, float width) {
    setFillColor(color, strength);
    GL11.glLineWidth(runtimeLineWidth(scaled(width)));
    GL11.glBegin(GL11.GL_LINE_LOOP);
    for (int index = 0; index < polygon.length; index += 2) {
      GL11.glVertex2f(polygon[index], polygon[index + 1]);
    }
    GL11.glEnd();
  }

  private void drawScratchPolygonOutline(Color color, float strength, float width) {
    drawScratchPolygonOutline(armorPolygonScratch, color, strength, width);
  }

  private void drawLocalLine(
      float x1, float y1, float x2, float y2, Color color, float strength, float width) {
    if (!(strength > 0f)) {
      return;
    }
    float originX = workstationPosition.getX();
    float originTop = workstationPosition.getY() + workstationPosition.getHeight();
    setFillColor(color, strength);
    GL11.glLineWidth(runtimeLineWidth(scaled(width)));
    GL11.glBegin(GL11.GL_LINES);
    GL11.glVertex2f(originX + scaled(x1), originTop - scaled(y1));
    GL11.glVertex2f(originX + scaled(x2), originTop - scaled(y2));
    GL11.glEnd();
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  void handleUiRenderFailure(String operation, Throwable failure) {
    if (uiRenderFailureLogged) {
      return;
    }
    uiRenderFailureLogged = true;
    session().workstationRebuildPending = true;
    try {
      session().logUiWarning("render lifecycle failed operation=" + operation, failure);
    } catch (RuntimeException | LinkageError loggingFailure) {
      return;
    }
  }

  /** 对话框关闭后立即断开引擎面板树引用，阻止隐藏控件继续保留输入、绘制和内存。 */
  void releaseWorkstationReferences() {
    if (!session().performanceReportWritten && !session().performanceSessionId.isEmpty()) {
      session().performanceReportWritten = true;
      Optional<String> report =
          RuntimePerformanceTelemetryV1.writeReport(
              session().campaignDiagnostics, session().performanceSessionId);
      if (report.isPresent()) {
        session().logUiSummary("performanceReport=" + report.get());
      }
    }
    session().nativeWorkstation = false;
    session().workstationRebuildPending = false;
    session().campaignPauseIntent = null;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    session().assetFilterSlideFrom = null;
    session().assetFilterSlideStartNanos = Long.MIN_VALUE;
    session().chartPeriodSlideFrom = null;
    session().chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    session().workstationInspectorOpen = true;
    workstationShowInspector = true;
    hoveredWorkstationRegion = null;
    hoverAccentRegion = null;
    hoverAccentBounds = null;
    hoverAccentSegments = Collections.emptyList();
    hoveredHeaderSlot = TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
    // 顶栏 root/view 过去漏清，而 WorkstationRegionPlugin 又会在关闭过渡期间继续被引擎调度，
    // 会在其它区域已清空后单独残留约一秒；这里必须与所有 retained 根一起释放。
    workstationHeaderUiRoot = null;
    workstationHeaderView = null;
    workstationHeaderLayout = null;
    workstationHeaderLayoutDirty = false;
    workstationHeaderNavigation = null;
    clearWorkstationNavigationView();
    clearContextHeaderView();
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    clearMarketScreenerView();
    clearPriceChartView();
    // 终端关闭后不保留旧页签；再次打开仍以热力图作为行情入口默认页。
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;
    session().marketHeatmapScope = MarketHeatmapScope.INDUSTRY;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    workstationPosition = null;
    quotePanelState = null;
    sectorBreadthTickerSnapshot = null;
    sectorBreadthTickerEntries = Collections.emptyList();
    chartReadoutLabel = null;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    workstationChartDrawCache.clear();
    session().businessTitleSnapshot = null;
    session().businessTitleCache.clear();
    chartIndicatorLegendLabel = null;
    workstationRegions.clear();
    positionHitRouter.clearAll();
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    workstationMarketContent = null;
    workstationCallbacks = null;
    session().selectedCatalogCompanyId = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    session().companyCatalogMigrationModalOpen = false;
    session().companyCatalogMigrationResult = null;
    marketRankingModalHost = null;
    marketRankingUiRoot = null;
    marketRankingView = null;
    session().marketRankingOpen = false;
    session().marketCompanyCardOpen = false;
    numericInputModalHost = null;
    session().numericInputTarget = null;
    session().numericInputDraft = "";
    session().numericInputError = null;
    session().ticketAutoBatch = true;
    exitPlanModalHost = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    session().exitPlanModalOpen = false;
    session().exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    session().exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    session().exitPlanPriceDraft = "";
    session().exitPlanPercentDraft = "10";
    session().exitPlanQuantityPercentage =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session().exitPlanTrailingDistanceBps = 500;
    session().exitPlanError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    session().runtimeSnapshot = Optional.empty();
    session().displayRuntimeSnapshot = Optional.empty();
    session().lastRuntimeFailureCode = null;
    session().renderedRuntime = Optional.empty();
    session().displayRuntime = Optional.empty();
    session().committedRuntimeRevision = null;
    session().riskProjectionSnapshot = null;
    session().riskProjectionRuntime = null;
    session().riskProjectionInstrumentId = null;
    session().riskProjectionCache = null;
    session().riskTimelineSnapshot = null;
    session().riskTimelineCache = null;
    session().instrumentMetadataSnapshot = null;
    session().instrumentMetadataRuntime = null;
    session().companyByInstrumentId = Collections.emptyMap();
    session().companyFinancialProjectionClassificationHash = null;
    session().companyFinancialProjectionDay = Long.MIN_VALUE;
    session().companyFinancialProjectionCatalogMode = false;
    session().companyFinancialProjectionMobileIncomeAdjustments = Collections.emptyMap();
    session().companyFinancialProjectionMobileMarketIds = Collections.emptySet();
    session().companyFinancialProjectionByInstrument = Collections.emptyMap();
    session().companyDisruptionProjectionByInstrument = Collections.emptyMap();
    session().clearCompanyValuationCache();
    session().companyNewsArchiveSnapshot = null;
    session().companyNewsArchiveRuntime = null;
    session().companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
    session().chartProjectionSnapshot = null;
    session().chartHistorySnapshot = null;
    session().chartHistoryInstrumentId = null;
    session().chartHistoryCache = Collections.emptyList();
    session().directPriceHistorySnapshot = null;
    session().directPriceHistoryInstrumentId = null;
    session().directPriceHistoryCache = Collections.emptyList();
    session().chartProjectionInstrumentId = null;
    session().chartProjectionPeriod = null;
    session().chartProjectionCache = Collections.emptyList();
    session().clearChartHotpathCaches();
    session().chartRenderSource = null;
    session().chartRenderStartIndex = -1;
    session().chartRenderEndIndex = -1;
    session().chartRenderIndicator = null;
    session().chartRenderSeries = null;
    session().chartOverlaySnapshot = null;
    session().chartOverlayInstrumentId = null;
    session().chartOverlayPointCount = -1;
    session().chartOverlayTick = Long.MIN_VALUE;
    session().chartOverlayPeriod = null;
    session().chartOverlayCache = Collections.emptyList();
    session().chartEventSnapshot = null;
    session().chartEventInstrumentId = null;
    session().chartEventPeriod = null;
    session().chartEventStartIndex = -1;
    session().chartEventEndExclusive = -1;
    session().chartEventMarkerCache = Collections.emptyList();
    session().snapshot = Optional.empty();
    activeWorkstationRegion = null;
    session().marketPage = 0;
    session().marketScrollRow = 0;
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;
    session().marketHeatmapScope = MarketHeatmapScope.INDUSTRY;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    session().companyListScrollRow = 0;
    session().marketGroupByFaction = false;
    session().companySearchState = new CompanySearchStateV1();
    session().companyFactionFilterId = null;
    session().companyIndustryFilterId = null;
    session().companyStatusFilter = null;
    session().orderFilter = OrderFilter.ALL;
    session().ordersViewFilter = org.sectorbourse.ui.OrdersViewFilterV1.ALL;
    session().terminalOrderHistory = false;
    session().selectedOrderId = null;
    session().ordersSearchQuery = "";
    session().ordersSearchFocused = false;
    session().ordersSortRecentFirst = true;
    session().accountActivityMode = AccountActivityModeV1.LEDGER;
    session().accountActivityPage = 0;
    session().accountCalendarCycle = Long.MIN_VALUE;
    session().accountCalendarMonth = 1;
    session().accountCalendarSelectedDay = Long.MIN_VALUE;
    session().uiRuntimeLog.flush();
    session().uiRuntimeLog.resetSessionBuffer();
    session().campaignDiagnostics = null;
    retainedRenderContext = null;
  }

  StarsectorUiRenderContext renderContext(float alphaMult) {
    if (retainedRenderContext == null) {
      retainedRenderContext =
          new StarsectorUiRenderContext(
              workstationPosition, alphaMult, UiTheme.defaults(), workstationScale);
    } else {
      retainedRenderContext.resetForFrame(
          workstationPosition, alphaMult, UiTheme.defaults(), workstationScale);
    }
    return retainedRenderContext;
  }

  void updateHoveredWorkstationRegion() {
    if (session().numericInputTarget != null
        || workstationPosition == null
        || workstationLayout == null
        || workstationClosing) {
      hoveredWorkstationRegion = null;
      applyHoveredHeaderSlot(TradingWorkstationHeaderLayoutV1.SlotV1.NONE);
      return;
    }
    float localX = logicalWidth(Mouse.getX() - workstationPosition.getX());
    float localY =
        logicalHeight(workstationPosition.getY() + workstationPosition.getHeight() - Mouse.getY());
    WorkstationRegionId next = null;
    if (workstationInspectorBounds != null
        && workstationInspectorVisible()
        && contains(workstationInspectorBounds, localX, localY)) {
      next = WorkstationRegionId.TICKET;
    } else {
      next = firstHoveredWorkstationRegion(localX, localY);
    }
    hoveredWorkstationRegion = next;
    TradingWorkstationHeaderLayoutV1.SlotV1 nextSlot =
        next == WorkstationRegionId.HEADER && workstationHeaderLayout != null
            ? workstationHeaderLayout.slotAt(localX, localY)
            : TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
    applyHoveredHeaderSlot(nextSlot);
  }

  WorkstationRegionId firstHoveredWorkstationRegion(float localX, float localY) {
    WorkstationRegionId region =
        containedWorkstationRegion(WorkstationRegionId.CHART, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.QUOTE, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.MARKET, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.TICKET, localX, localY);
    if (region != null) {
      return region;
    }
    return containedWorkstationRegion(WorkstationRegionId.HEADER, localX, localY);
  }

  WorkstationRegionId containedWorkstationRegion(
      WorkstationRegionId id, float localX, float localY) {
    TradingWorkstationLayoutV1.Bounds bounds = workstationRegionBounds(id);
    return bounds != null
            && bounds.width() > 0f
            && bounds.height() > 0f
            && contains(bounds, localX, localY)
        ? id
        : null;
  }

  void applyHoveredHeaderSlot(TradingWorkstationHeaderLayoutV1.SlotV1 nextSlot) {
    if (Objects.equals(hoveredHeaderSlot, nextSlot)) {
      return;
    }
    hoveredHeaderSlot = nextSlot;
    if (workstationHeaderView != null && workstationHeaderView.setHoveredSlot(nextSlot)) {
      workstationHeaderLayoutDirty = true;
    }
  }

  boolean workstationInspectorVisible() {
    return workstationShowInspector
        && workstationInspectorBounds != null
        && session().workstationInspectorOpen;
  }

  TradingWorkstationLayoutV1.Bounds workstationRegionBounds(WorkstationRegionId id) {
    if (workstationLayout == null || id == null) {
      return null;
    }
    switch (id) {
      case HEADER:
        return workstationLayout.header();
      case MARKET:
        return workstationLayout.marketWatch();
      case QUOTE:
        return workstationLayout.quote();
      case CHART:
        return workstationLayout.chart();
      case TICKET:
        return workstationInspectorBounds;
      default:
        return null;
    }
  }

  static boolean contains(TradingWorkstationLayoutV1.Bounds bounds, float localX, float localY) {
    return localX >= bounds.x()
        && localX <= bounds.right()
        && localY >= bounds.y()
        && localY <= bounds.bottom();
  }

  /** 当前页面 registered 的舷窗洞；仅当测量来源工作区仍是当前页面时生效。 */
  UiRect activeWorkstationPorthole() {
    return activeWorkstationPorthole(0);
  }

  @Override
  int activeWorkstationPortholeCount() {
    if (workstationLayout == null
        || workstationPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationPortholeWorkspace) {
      return 0;
    }
    return Math.max(0, Math.min(workstationPortholes.length, workstationPortholeCount));
  }

  @Override
  UiRect activeWorkstationPorthole(int index) {
    if (index < 0
        || index >= activeWorkstationPortholeCount()
        || workstationPortholes[index] == null
        || !workstationPortholes[index].isPositive()) {
      return UiRect.EMPTY;
    }
    return workstationPortholes[index];
  }

  /**
   * 记录由 retained 内容真实测量得到的舷窗洞（内容视图局部坐标，转换为工作站局部坐标）。
   *
   * <p>内容填满时传入空矩形即清除，不存在写死的舷窗坐标。
   */
  void setWorkstationPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationPortholeWorkspace) {
      workstationPortholeWorkspace = workspace;
      workstationPortholeBounds = UiRect.EMPTY;
      workstationPortholeCount = 0;
      for (int index = 0; index < workstationPortholes.length; index++) {
        workstationPortholes[index] = UiRect.EMPTY;
      }
    }
    if (localBounds == null || !localBounds.isPositive() || workstationLayout == null) {
      workstationPortholeBounds = UiRect.EMPTY;
      workstationPortholeCount = 0;
      workstationPortholes[0] = UiRect.EMPTY;
      return;
    }
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    workstationPortholeBounds =
        UiRect.hostBounds(
            chart.x() + localBounds.x(),
            chart.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
    workstationPortholes[0] = workstationPortholeBounds;
    for (int index = 1; index < workstationPortholes.length; index++) {
      workstationPortholes[index] = UiRect.EMPTY;
    }
    workstationPortholeCount = 1;
  }

  /**
   * 同步一个页面声明的全部主内容舷窗。
   *
   * <p>只复制正面积开口并保持调用顺序，第一项仍写入旧的单舷窗字段以兼容现有诊断读取。 每次最多接收四个开口，避免外部列表异常增长拖垮固定容量 GL 挖空缓冲。
   */
  @Override
  void setWorkstationPortholes(WorkspaceId workspace, List<UiRect> localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationPortholeWorkspace) {
      workstationPortholeWorkspace = workspace;
      workstationPortholeBounds = UiRect.EMPTY;
      workstationPortholeCount = 0;
      for (int index = 0; index < workstationPortholes.length; index++) {
        workstationPortholes[index] = UiRect.EMPTY;
      }
    }
    for (int index = 0; index < workstationPortholes.length; index++) {
      workstationPortholes[index] = UiRect.EMPTY;
    }
    workstationPortholeCount = 0;
    workstationPortholeBounds = UiRect.EMPTY;
    if (localBounds == null || localBounds.isEmpty() || workstationLayout == null) {
      return;
    }
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    for (UiRect local : localBounds) {
      if (workstationPortholeCount >= workstationPortholes.length) {
        break;
      }
      if (local == null || !local.isPositive()) {
        continue;
      }
      workstationPortholes[workstationPortholeCount++] =
          UiRect.hostBounds(
              chart.x() + local.x(), chart.y() + local.y(), local.width(), local.height());
    }
    if (workstationPortholeCount > 0) {
      workstationPortholeBounds = workstationPortholes[0];
    }
  }

  /** 右侧面板的舷窗洞；仅当测量来源仍是当前页面且检查器可见时生效。 */
  UiRect activeWorkstationInspectorPorthole() {
    if (workstationLayout == null
        || !workstationShowInspector
        || workstationInspectorBounds == null
        || workstationInspectorPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationInspectorPortholeWorkspace
        || !workstationInspectorPortholeBounds.isPositive()) {
      return UiRect.EMPTY;
    }
    return workstationInspectorPortholeBounds;
  }

  /** 记录右侧票据/侧栏 retained 内容测量出的舷窗洞（转换为工作站局部坐标）。 */
  void setWorkstationInspectorPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationInspectorPortholeWorkspace) {
      workstationInspectorPortholeWorkspace = workspace;
      workstationInspectorPortholeBounds = UiRect.EMPTY;
    }
    if (localBounds == null || !localBounds.isPositive() || workstationInspectorBounds == null) {
      workstationInspectorPortholeBounds = UiRect.EMPTY;
      return;
    }
    TradingWorkstationLayoutV1.Bounds inspector = workstationInspectorBounds;
    workstationInspectorPortholeBounds =
        UiRect.hostBounds(
            inspector.x() + localBounds.x(),
            inspector.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
  }

  /** 左栏列表的舷窗洞；仅当测量来源仍是当前页面且左栏存在时生效。 */
  UiRect activeWorkstationRailPorthole() {
    if (workstationLayout == null
        || workstationRailPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationRailPortholeWorkspace
        || !workstationRailPortholeBounds.isPositive()
        || workstationLayout.marketWatch().width() <= 0f) {
      return UiRect.EMPTY;
    }
    return workstationRailPortholeBounds;
  }

  /** 记录左栏 retained 列表测量出的舷窗洞（转换为工作站局部坐标）。 */
  void setWorkstationRailPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationRailPortholeWorkspace) {
      workstationRailPortholeWorkspace = workspace;
      workstationRailPortholeBounds = UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds rail =
        workstationLayout == null ? null : workstationLayout.marketWatch();
    if (localBounds == null || !localBounds.isPositive() || rail == null || rail.width() <= 0f) {
      workstationRailPortholeBounds = UiRect.EMPTY;
      return;
    }
    workstationRailPortholeBounds =
        UiRect.hostBounds(
            rail.x() + localBounds.x(),
            rail.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
  }

  /** 在 GL 中按工作站局部坐标填充一个屏幕矩形。 */
  void drawLocalRect(
      Color color, float localX, float localY, float width, float height, float alpha) {
    if (width <= 0f || height <= 0f || !(alpha > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + scaled(localX),
        workstationPosition.getY() + workstationPosition.getHeight() - scaled(localY),
        scaled(width),
        scaled(height),
        0f,
        clamp01(alpha),
        clamp01(alpha),
        true,
        scaled(1f));
  }

  /** 在 GL 中按工作站局部坐标填充圆角矩形。 */
  void drawRoundedLocalRect(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha) {
    if (width <= 0f || height <= 0f || !(alpha > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + scaled(localX),
        workstationPosition.getY() + workstationPosition.getHeight() - scaled(localY),
        scaled(width),
        scaled(height),
        scaled(radius),
        clamp01(alpha),
        clamp01(alpha),
        true,
        scaled(1f));
  }

  /** 在 GL 中按工作站局部坐标描边圆角矩形。 */
  void drawRoundedLocalOutline(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha,
      float lineWidth) {
    if (width <= 0f || height <= 0f || !(alpha > 0f) || !(lineWidth > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + scaled(localX),
        workstationPosition.getY() + workstationPosition.getHeight() - scaled(localY),
        scaled(width),
        scaled(height),
        scaled(radius),
        clamp01(alpha),
        clamp01(alpha),
        false,
        scaled(lineWidth));
  }

  /**
   * 填充带单个圆角舷窗开口的面板。
   *
   * <p>外轮廓与开口轮廓组成一条闭合三角形带，整块面板一次写出；开口内不写入任何像素，底层 Campaign 星图保持可见。该路径每帧执行，顶点写入固定缓冲，不创建临时集合。
   */
  void drawRoundedLocalWithHole(
      Color color,
      float x,
      float y,
      float width,
      float height,
      float radius,
      float alpha,
      UiRect hole) {
    float strength = clamp01(alpha);
    if (width <= 0f || height <= 0f || !(strength > 0f)) {
      return;
    }
    if (hole == null
        || !hole.isPositive()
        || hole.x() < x + 1f
        || hole.right() > x + width - 1f
        || hole.y() < y + 1f
        || hole.bottom() > y + height - 1f) {
      drawRoundedLocalRect(color, x, y, width, height, radius, strength);
      return;
    }
    float outerRadius = Math.max(0f, Math.min(radius, Math.min(width, height) * 0.5f));
    float holeRadius = TradingWorkstationPortholeV1.openingRadius(hole.width(), hole.height());
    int floatCount =
        TradingWorkstationPortholeV1.writeRingVertices(
            x,
            y,
            width,
            height,
            outerRadius,
            hole.x(),
            hole.y(),
            hole.width(),
            hole.height(),
            holeRadius,
            portholeRingVertices);
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LIGHTING_BIT | GL11.GL_COLOR_BUFFER_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glDisable(GL11.GL_DEPTH_TEST);
      GL11.glDisable(GL11.GL_STENCIL_TEST);
      GL11.glDisable(GL11.GL_ALPHA_TEST);
      GL11.glDisable(GL11.GL_LINE_SMOOTH);
      GL11.glDisable(GL11.GL_POLYGON_SMOOTH);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      setFillColor(color, strength);
      float originX = workstationPosition.getX();
      float originTop = workstationPosition.getY() + workstationPosition.getHeight();
      GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
      for (int index = 0; index < floatCount; index += 2) {
        GL11.glVertex2f(
            originX + scaled(portholeRingVertices[index]),
            originTop - scaled(portholeRingVertices[index + 1]));
      }
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  /**
   * 绘制可验证的舷窗装甲框与静态观测辅助。
   *
   * <p>不再铺任何玻璃色调膜，也不绘制斜向反光。标准框包含外沿、内沿和四枚铆钉；强化框额外 增加两层冷蓝结构线。边框高光以 7.2 秒周期轻微呼吸，幅度上限 12%，只改变轮廓透明度，
   * 不遮挡窗外星图，也不依赖着色器或离屏缓冲。
   */
  void drawWorkstationPortholeFrame(UiRect hole, float alpha, long animationTimeNanos) {
    if (hole == null || !hole.isPositive()) {
      return;
    }
    float strength = clamp01(alpha);
    PortholeVisualSettingsV1 settings = session().portholeVisualSettings;
    if (settings == null) {
      settings = PortholeVisualSettingsV1.defaults();
    }
    float glow = Math.max(0f, Math.min(1.8f, settings.frameGlowMultiplier()));
    float breathing =
        0.94f + 0.06f * TradingWorkstationPortholeV1.breathingPhase(animationTimeNanos);
    float rimStrength = strength * glow * breathing;
    float band = TradingWorkstationPortholeV1.FRAME_BAND + (settings.reinforcedFrame() ? 1.5f : 0f);
    float radius = TradingWorkstationPortholeV1.openingRadius(hole.width(), hole.height());

    int steps = Math.max(1, Math.round(band));
    float stepWidth = band / steps;
    for (int step = 0; step < steps; step++) {
      float offset = (step + 0.5f) * stepWidth;
      drawRoundedLocalOutline(
          WORKSTATION_PORTHOLE_BAND_COLORS[
              Math.min(step, WORKSTATION_PORTHOLE_BAND_COLORS.length - 1)],
          hole.x() - offset,
          hole.y() - offset,
          hole.width() + offset * 2f,
          hole.height() + offset * 2f,
          radius + offset,
          strength * 0.96f,
          stepWidth + 0.15f);
    }
    float outer = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET;
    drawRoundedLocalOutline(
        WORKSTATION_FLOW_CORE,
        hole.x() - outer - (settings.reinforcedFrame() ? 2.2f : 0f),
        hole.y() - outer - (settings.reinforcedFrame() ? 2.2f : 0f),
        hole.width() + (outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f,
        hole.height() + (outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f,
        radius + outer + (settings.reinforcedFrame() ? 2.2f : 0f),
        rimStrength * 0.34f,
        settings.reinforcedFrame() ? 1.6f : 1.1f);
    drawRoundedLocalOutline(
        WORKSTATION_PORTHOLE_OUTER,
        hole.x() - outer,
        hole.y() - outer,
        hole.width() + outer * 2f,
        hole.height() + outer * 2f,
        radius + outer,
        strength * 0.88f,
        1.2f);
    drawRoundedLocalOutline(
        WORKSTATION_PORTHOLE_INNER,
        hole.x() - 0.4f,
        hole.y() - 0.4f,
        hole.width() + 0.8f,
        hole.height() + 0.8f,
        radius,
        strength * 0.92f,
        2f);
    float inset = TradingWorkstationPortholeV1.FRAME_HIGHLIGHT_INSET;
    drawRoundedLocalOutline(
        WORKSTATION_FLOW_CORE,
        hole.x() + inset,
        hole.y() + inset,
        Math.max(1f, hole.width() - inset * 2f),
        Math.max(1f, hole.height() - inset * 2f),
        Math.max(1f, radius - inset),
        rimStrength * 0.62f,
        1.2f);
    if (settings.reinforcedFrame()) {
      drawRoundedLocalOutline(
          WORKSTATION_ARMOR_HIGHLIGHT,
          hole.x() + 6.2f,
          hole.y() + 6.2f,
          Math.max(1f, hole.width() - 12.4f),
          Math.max(1f, hole.height() - 12.4f),
          Math.max(1f, radius - 6.2f),
          rimStrength * 0.44f,
          1f);
    }
    drawPortholeObservationAids(hole, radius, settings, strength, glow, animationTimeNanos);
    float diag = (radius + band * 0.5f) * 0.70710678f;
    drawPortholeRivet(hole.x() + radius - diag, hole.y() + radius - diag, strength);
    drawPortholeRivet(hole.right() - radius + diag, hole.y() + radius - diag, strength);
    drawPortholeRivet(hole.x() + radius - diag, hole.bottom() - radius + diag, strength);
    drawPortholeRivet(hole.right() - radius + diag, hole.bottom() - radius + diag, strength);
  }

  /**
   * 绘制静态十字准线与方位刻度，只作用于足够大的完整观景窗。
   *
   * <p>所有线段一次批提交；准星以 5.6 秒轻微明暗呼吸，刻度保持恒定，避免闪烁干扰观察。 内嵌的小舷窗保持纯净，不承载仪表标记。
   */
  private void drawPortholeObservationAids(
      UiRect hole,
      float radius,
      PortholeVisualSettingsV1 settings,
      float strength,
      float glow,
      long animationTimeNanos) {
    if (workstationPosition == null
        || hole.width() < 440f
        || hole.height() < 260f
        || (!settings.crosshairEnabled() && !settings.bearingTicksEnabled())) {
      return;
    }
    float centerX = hole.x() + hole.width() * 0.5f;
    float centerY = hole.y() + hole.height() * 0.5f;
    float glowScale = Math.max(0.35f, Math.min(1.65f, glow));
    float pulse =
        0.50f + 0.10f * (float) Math.sin(animationTimeNanos * (Math.PI * 2d / 5_600_000_000d));
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glDisable(GL11.GL_DEPTH_TEST);
      GL11.glDisable(GL11.GL_STENCIL_TEST);
      GL11.glDisable(GL11.GL_ALPHA_TEST);
      GL11.glDisable(GL11.GL_POLYGON_SMOOTH);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(runtimeLineWidth(scaled(1.1f)));
      float originX = workstationPosition.getX();
      float originTop = workstationPosition.getY() + workstationPosition.getHeight();
      GL11.glBegin(GL11.GL_LINES);
      if (settings.crosshairEnabled()) {
        setFillColor(WORKSTATION_FLOW_CORE, strength * glowScale * pulse);
        float gap = 8f;
        float arm = 20f;
        emitLocalLine(originX, originTop, centerX - gap - arm, centerY, centerX - gap, centerY);
        emitLocalLine(originX, originTop, centerX + gap, centerY, centerX + gap + arm, centerY);
        emitLocalLine(originX, originTop, centerX, centerY - gap - arm, centerX, centerY - gap);
        emitLocalLine(originX, originTop, centerX, centerY + gap, centerX, centerY + gap + arm);
      }
      if (settings.bearingTicksEnabled()) {
        setFillColor(WORKSTATION_INFO, strength * glowScale * 0.62f);
        float left = hole.x() + radius + 16f;
        float right = hole.right() - radius - 16f;
        float top = hole.y() + 14f;
        float bottom = hole.bottom() - 14f;
        int horizontalTicks = 12;
        for (int index = 0; index <= horizontalTicks; index++) {
          float x = left + (right - left) * index / horizontalTicks;
          float length = index == horizontalTicks / 2 ? 9f : 6f;
          emitLocalLine(originX, originTop, x, top, x, top + length);
          emitLocalLine(originX, originTop, x, bottom - length, x, bottom);
        }
        float upper = hole.y() + radius + 16f;
        float lower = hole.bottom() - radius - 16f;
        float leftEdge = hole.x() + 14f;
        float rightEdge = hole.right() - 14f;
        int verticalTicks = 8;
        for (int index = 0; index <= verticalTicks; index++) {
          float y = upper + (lower - upper) * index / verticalTicks;
          float length = index == verticalTicks / 2 ? 9f : 6f;
          emitLocalLine(originX, originTop, leftEdge, y, leftEdge + length, y);
          emitLocalLine(originX, originTop, rightEdge - length, y, rightEdge, y);
        }
      }
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  private void emitLocalLine(
      float originX, float originTop, float x1, float y1, float x2, float y2) {
    GL11.glVertex2f(originX + scaled(x1), originTop - scaled(y1));
    GL11.glVertex2f(originX + scaled(x2), originTop - scaled(y2));
  }

  void drawPortholeRivet(float centerX, float centerY, float strength) {
    drawRoundedLocalRect(
        WORKSTATION_PORTHOLE_RIVET, centerX - 2.2f, centerY - 2.2f, 4.4f, 4.4f, 2.2f, strength);
    drawRoundedLocalRect(
        WORKSTATION_PORTHOLE_RIVET_LIGHT,
        centerX - 1.4f,
        centerY - 1.4f,
        2.8f,
        2.8f,
        1.4f,
        strength);
  }

  /** 用圆角玻璃底板填充数据面板，并在顶部到底部之间做轻微明度渐变。 */
  void drawRoundedBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      long animationTimeNanos) {
    drawRoundedBounds(color, bounds, alpha, radius, true, animationTimeNanos);
  }

  /** 命令栏只绘制壳层不可替代的外圈复合装甲；内部卡片与按钮由 retained Header 统一拥有。 */
  void drawHeaderSegments(float alpha) {
    if (workstationHeaderLayout == null || workstationLayout == null) {
      return;
    }
    TradingWorkstationLayoutV1.Bounds header = workstationLayout.header();
    if (header.width() <= 0f || header.height() <= 0f) {
      return;
    }
    // 整条命令栏是一块冷白复合装甲；导航凹槽和选中滑块由 retained 节点叠在其上。
    drawArmorPanel(
        header.x() + 1f,
        header.y() + 1f,
        Math.max(1f, header.width() - 2f),
        Math.max(1f, header.height() - 2f),
        WORKSTATION_PANEL_ALT,
        alpha);
  }

  /** 覆盖式详情必须完全截断底层文字和装饰，不参与渐变；几何仍是带厚度装甲框。 */
  void drawRoundedSolidBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      long animationTimeNanos) {
    drawRoundedBounds(color, bounds, alpha, radius, false, animationTimeNanos);
  }

  void drawRoundedBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean gradient,
      long animationTimeNanos) {
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    float strength = clamp01(alpha);
    if (!(strength > 0f)) {
      return;
    }
    float topAlpha =
        gradient ? clamp01(TradingWorkstationSurfaceV1.panelTopAlpha(alpha)) : strength;
    float bottomAlpha =
        gradient ? clamp01(alpha * TradingWorkstationSurfaceV1.PANEL_BOTTOM_FACTOR) : strength;
    drawArmorBounds(color, bounds, radius, strength, topAlpha, bottomAlpha);
  }

  /**
   * 把一级工作区面板画成有真实厚度的复合装甲框。
   *
   * <p>从外到内依次写入冷蓝外沿、亮色倒角、深色槽和内嵌数据面；每层都是带实际宽度的 凸八边形填充，而不是在圆角矩形上重复描线。面板内容尚由后续 retained View 绘制，
   * 因此这些底色层不会覆盖文字或命中区。
   */
  private void drawArmorBounds(
      Color faceColor,
      TradingWorkstationLayoutV1.Bounds bounds,
      float requestedRadius,
      float strength,
      float topAlpha,
      float bottomAlpha) {
    float x = bounds.x();
    float y = bounds.y();
    float width = Math.max(1f, bounds.width());
    float height = Math.max(1f, bounds.height());
    float large = TradingWorkstationChromeV1.panelLargeCut(width, height, requestedRadius);
    if (large <= 0.5f) {
      drawRoundedLocalRect(faceColor, x, y, width, height, requestedRadius, strength);
      return;
    }
    float small = TradingWorkstationChromeV1.panelSmallCut(large, 0f);
    boolean dark = UiTheme.defaults().colors().isDarkMode();
    Color lipColor = dark ? WORKSTATION_ARMOR_LIGHT : WORKSTATION_ARMOR_HIGHLIGHT;
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LIGHTING_BIT | GL11.GL_COLOR_BUFFER_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glDisable(GL11.GL_DEPTH_TEST);
      GL11.glDisable(GL11.GL_STENCIL_TEST);
      GL11.glDisable(GL11.GL_ALPHA_TEST);
      GL11.glDisable(GL11.GL_POLYGON_SMOOTH);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      if (!drawArmorCoverageFill(
          x, y, width, height, large, small, large, small, WORKSTATION_ACCENT, strength)) {
        buildArmorPolygon(armorPolygonScratch, x, y, width, height, large, small, large, small);
        drawScratchPolygonFill(WORKSTATION_ACCENT, strength);
      }
      float highlightInset = TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND;
      float highlightLarge =
          TradingWorkstationChromeV1.insetArmorRingCut(large, highlightInset, highlightInset);
      float highlightSmall =
          TradingWorkstationChromeV1.insetArmorRingCut(small, highlightInset, highlightInset);
      float highlightWidth = Math.max(1f, width - highlightInset * 2f);
      float highlightHeight = Math.max(1f, height - highlightInset * 2f);
      float highlightAlpha =
          strength
              * (dark
                  ? TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_DARK
                  : TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_LIGHT);
      if (!drawArmorCoverageFill(
          x + highlightInset,
          y + highlightInset,
          highlightWidth,
          highlightHeight,
          highlightLarge,
          highlightSmall,
          highlightLarge,
          highlightSmall,
          lipColor,
          highlightAlpha)) {
        buildArmorPolygon(
            armorPolygonScratch,
            x + highlightInset,
            y + highlightInset,
            highlightWidth,
            highlightHeight,
            highlightLarge,
            highlightSmall,
            highlightLarge,
            highlightSmall);
        drawScratchPolygonFill(lipColor, highlightAlpha);
      }
      float highlightBand = TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND;
      float channelInset =
          TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND
              + TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND;
      float channelLarge =
          TradingWorkstationChromeV1.insetArmorRingCut(
              highlightLarge, highlightBand, highlightBand);
      float channelSmall =
          TradingWorkstationChromeV1.insetArmorRingCut(
              highlightSmall, highlightBand, highlightBand);
      float channelWidth = Math.max(1f, width - channelInset * 2f);
      float channelHeight = Math.max(1f, height - channelInset * 2f);
      float channelAlpha = strength * TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_ALPHA;
      if (!drawArmorCoverageFill(
          x + channelInset,
          y + channelInset,
          channelWidth,
          channelHeight,
          channelLarge,
          channelSmall,
          channelLarge,
          channelSmall,
          WORKSTATION_ARMOR_SHADE,
          channelAlpha)) {
        buildArmorPolygon(
            armorPolygonScratch,
            x + channelInset,
            y + channelInset,
            channelWidth,
            channelHeight,
            channelLarge,
            channelSmall,
            channelLarge,
            channelSmall);
        drawScratchPolygonFill(WORKSTATION_ARMOR_SHADE, channelAlpha);
      }
      // 外圈、亮带、暗槽和面层统一按平均法向厚度平行内缩；每一层都位于下层实色内部，
      // 倒角连续而没有共线抗锯齿造成的白缝。
      float channelBand = TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND;
      float faceLarge =
          TradingWorkstationChromeV1.insetArmorFaceCut(channelLarge, channelBand, channelBand);
      float faceSmall =
          TradingWorkstationChromeV1.insetArmorFaceCut(channelSmall, channelBand, channelBand);
      float totalBand = TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND;
      float faceX = x + totalBand;
      float faceY = y + totalBand;
      float faceWidth = Math.max(1f, width - totalBand * 2f);
      float faceHeight = Math.max(1f, height - totalBand * 2f);
      // 旧渐变在整个一级面板高度内插值；覆盖率实心面虽从 faceY 开始，仍换算回原高度区间取端点
      // alpha，保证抗锯齿改造不悄悄改变面板底部亮度或半透明叠色。
      float faceTopAlpha = topAlpha + (bottomAlpha - topAlpha) * clamp01((faceY - y) / height);
      float faceBottomAlpha =
          topAlpha + (bottomAlpha - topAlpha) * clamp01((faceY + faceHeight - y) / height);
      if (!drawArmorCoverageGradient(
          faceX,
          faceY,
          faceWidth,
          faceHeight,
          faceLarge,
          faceSmall,
          faceLarge,
          faceSmall,
          faceColor,
          faceTopAlpha,
          faceBottomAlpha)) {
        buildArmorPolygon(
            armorPolygonScratch,
            faceX,
            faceY,
            faceWidth,
            faceHeight,
            faceLarge,
            faceSmall,
            faceLarge,
            faceSmall);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        drawScratchPolygonGradientFill(
            faceColor,
            workstationPosition.getY() + workstationPosition.getHeight() - scaled(y),
            workstationPosition.getY() + workstationPosition.getHeight() - scaled(y + height),
            topAlpha,
            bottomAlpha);
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  /** 用当前复用凸八边形缓冲写一面上下透明度不同的数据面，热路径不创建临时数组。 */
  private void drawScratchPolygonGradientFill(
      Color color, float screenTop, float screenBottom, float topAlpha, float bottomAlpha) {
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    for (int index = 0; index < armorPolygonScratch.length; index += 2) {
      setPanelVertex(
          armorPolygonScratch[index],
          armorPolygonScratch[index + 1],
          screenTop,
          screenBottom,
          color,
          topAlpha,
          bottomAlpha);
    }
    // 渐变填充沿用同一凸八边形缓冲，末尾必须重新提交首顶点闭合三角扇，
    // 否则主面板和卡片面层同样会沿左上角到中心漏出底图。
    setPanelVertex(
        armorPolygonScratch[0],
        armorPolygonScratch[1],
        screenTop,
        screenBottom,
        color,
        topAlpha,
        bottomAlpha);
    GL11.glEnd();
  }

  /** 在屏幕坐标中绘制共享圆角面板；GL 三角扇与预览 RoundRectangle 共享同一半径 token。 */
  static void drawRoundedScreenShape(
      Color color,
      float left,
      float top,
      float width,
      float height,
      float requestedRadius,
      float topAlpha,
      float bottomAlpha,
      boolean fill,
      float lineWidth) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    float right = left + width;
    float bottom = top - height;
    float radius = Math.max(0f, Math.min(requestedRadius, Math.min(width, height) * 0.5f));
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_LIGHTING_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    if (fill) {
      GL11.glShadeModel(GL11.GL_SMOOTH);
      GL11.glBegin(GL11.GL_TRIANGLE_FAN);
      setFillColor(color, (topAlpha + bottomAlpha) * 0.5f);
      GL11.glVertex2f((left + right) * 0.5f, (top + bottom) * 0.5f);
      emitRoundedContour(left, top, right, bottom, radius, color, topAlpha, bottomAlpha, true);
      // 与共享切角面一致，填充后重复圆角轮廓首点，补齐最后一枚中心扇片。
      emitRoundedContourStart(left, top, bottom, radius, color, topAlpha, bottomAlpha, true);
      GL11.glEnd();
      if (radius > 0.5f) {
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth(runtimeLineWidth(1f));
        GL11.glBegin(GL11.GL_LINE_LOOP);
        emitRoundedContour(left, top, right, bottom, radius, color, topAlpha, bottomAlpha, false);
        GL11.glEnd();
      }
    } else {
      setFillColor(color, topAlpha);
      GL11.glEnable(GL11.GL_LINE_SMOOTH);
      GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
      GL11.glLineWidth(runtimeLineWidth(lineWidth));
      GL11.glBegin(GL11.GL_LINE_LOOP);
      emitRoundedContour(left, top, right, bottom, radius, color, topAlpha, bottomAlpha, false);
      GL11.glEnd();
    }
    GL11.glPopAttrib();
  }

  private static void emitRoundedContour(
      float left,
      float top,
      float right,
      float bottom,
      float radius,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    emitRoundedContourStart(left, top, bottom, radius, color, topAlpha, bottomAlpha, fill);
    if (radius <= 0.5f) {
      emitRoundedVertex(right, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(left, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
    } else {
      emitRoundedVertex(left + radius, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right - radius, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          right - radius, top - radius, radius, 0, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right, bottom + radius, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          right - radius,
          bottom + radius,
          radius,
          1,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
      emitRoundedVertex(left + radius, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          left + radius,
          bottom + radius,
          radius,
          2,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
      emitRoundedVertex(left, top - radius, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          left + radius, top - radius, radius, 3, top, bottom, color, topAlpha, bottomAlpha, fill);
    }
  }

  /** 提交圆角轮廓首点；填充三角扇在末尾再次调用，描边线环则自动闭合。 */
  private static void emitRoundedContourStart(
      float left,
      float top,
      float bottom,
      float radius,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    float startX = radius <= 0.5f ? left : left + radius;
    emitRoundedVertex(startX, top, top, bottom, color, topAlpha, bottomAlpha, fill);
  }

  static void emitRoundedArc(
      float centerX,
      float centerY,
      float radius,
      int quadrant,
      float top,
      float bottom,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    int steps =
        Math.max(6, Math.min(MAX_ROUNDED_ARC_STEPS, (int) Math.ceil(Math.max(0f, radius) * 1.4f)));
    ArcUnit unit = ARC_UNITS[steps];
    for (int step = 1; step <= steps; step++) {
      float cosine = unit.cosine[step];
      float sine = unit.sine[step];
      float x;
      float y;
      switch (quadrant) {
        case 0:
          x = centerX + sine * radius;
          y = centerY + cosine * radius;
          break;
        case 1:
          x = centerX + cosine * radius;
          y = centerY - sine * radius;
          break;
        case 2:
          x = centerX - sine * radius;
          y = centerY - cosine * radius;
          break;
        default:
          x = centerX - cosine * radius;
          y = centerY + sine * radius;
          break;
      }
      emitRoundedVertex(x, y, top, bottom, color, topAlpha, bottomAlpha, fill);
    }
  }

  static void emitRoundedVertex(
      float x,
      float y,
      float top,
      float bottom,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    if (fill) {
      setPanelVertex(x, y, top, bottom, color, topAlpha, bottomAlpha);
    } else {
      setFillColor(color, topAlpha);
      GL11.glVertex2f(x, y);
    }
  }

  static float runtimeLineWidth(float logicalWidth) {
    float scale = 1f;
    try {
      scale = Math.max(1f, Global.getSettings().getScreenScaleMult());
    } catch (RuntimeException | LinkageError ignored) {
      scale = 1f;
    }
    return Math.max(1f, logicalWidth * scale);
  }

  static void setPanelVertex(
      float x, float y, float top, float bottom, Color color, float topAlpha, float bottomAlpha) {
    float ratio = clamp01((top - y) / Math.max(1f, top - bottom));
    setFillColor(color, topAlpha + (bottomAlpha - topAlpha) * ratio);
    GL11.glVertex2f(x, y);
  }

  /** 仅在当前 hover 区域绘制共享强调段，不保留常驻装饰、ASCII 或旧轮廓层。 */
  void drawWorkstationHoverAccents(float alphaMult) {
    if (workstationLayout == null
        || workstationPosition == null
        || hoveredWorkstationRegion == null
        || hoveredWorkstationRegion == WorkstationRegionId.HEADER) {
      return;
    }
    TradingWorkstationLayoutV1.Bounds hoverBounds =
        workstationRegionBounds(hoveredWorkstationRegion);
    if (hoverBounds == null) {
      return;
    }
    if (hoverAccentRegion != hoveredWorkstationRegion || hoverAccentBounds != hoverBounds) {
      hoverAccentRegion = hoveredWorkstationRegion;
      hoverAccentBounds = hoverBounds;
      hoverAccentSegments = TradingWorkstationChromeV1.hoverAccentSegments(hoverBounds);
    }
    float hostX = workstationPosition.getX();
    float hostTop = workstationPosition.getY() + workstationPosition.getHeight();
    drawHoveredPanelAccents(hostX, hostTop, hoverAccentSegments, clamp01(alphaMult));
  }

  /** 悬浮区域使用共享的圆角强调段，不把相邻面板连成一整块。 */
  void drawHoveredPanelAccents(
      float hostX,
      float hostTop,
      List<TradingWorkstationChromeV1.SegmentV1> segments,
      float alpha) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(scaled(1.25f)));
    GL11.glBegin(GL11.GL_LINES);
    for (TradingWorkstationChromeV1.SegmentV1 segment : segments) {
      setLineColor(chromeToneColor(segment.tone()), clamp01(alpha * segment.alpha()));
      GL11.glVertex2f(hostX + scaled(segment.x1()), hostTop - scaled(segment.y1()));
      GL11.glVertex2f(hostX + scaled(segment.x2()), hostTop - scaled(segment.y2()));
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  static Color chromeToneColor(TradingWorkstationChromeV1.Tone tone) {
    switch (tone) {
      case ACCENT:
        return WORKSTATION_ACCENT;
      case INFO:
        return WORKSTATION_INFO;
      case WARM:
        return WORKSTATION_WARM;
      case EDGE:
      default:
        return WORKSTATION_EDGE;
    }
  }

  static void setLineColor(Color color, float alphaMult) {
    setFillColor(color, alphaMult);
  }

  static void setFillColor(Color color, float alphaMult) {
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, clamp01(alphaMult));
  }

  static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }

  @Override
  public void processInput(List<InputEventAPI> events) {
    if (workstationClosing || events == null || events.isEmpty()) {
      return;
    }
    for (InputEventAPI event : events) {
      if (event != null && (event.isLMBDownEvent() || event.isLMBUpEvent())) {
        pointerReleaseGraceStartedNanos = Long.MIN_VALUE;
        break;
      }
    }
    boolean modalInputActiveAtStart = modalOverlayOpen();
    try {
      processInputEvents(events);
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure("process-input", failure);
    } finally {
      if (modalInputActiveAtStart
          || session().companyCatalogMigrationModalOpen
          || session().numericInputTarget != null
          || session().exitPlanModalOpen) {
        ModalInputCaptureV1.captureResidual(events);
      }
    }
  }

  private static final class ArcUnit {
    private final float[] cosine;
    private final float[] sine;

    private ArcUnit(int steps) {
      cosine = new float[steps + 1];
      sine = new float[steps + 1];
      for (int index = 0; index <= steps; index++) {
        double angle = (Math.PI * 0.5) * index / steps;
        cosine[index] = (float) Math.cos(angle);
        sine[index] = (float) Math.sin(angle);
      }
    }
  }

  private static ArcUnit[] buildArcUnits() {
    ArcUnit[] units = new ArcUnit[MAX_ROUNDED_ARC_STEPS + 1];
    for (int steps = 1; steps < units.length; steps++) {
      units[steps] = new ArcUnit(steps);
    }
    return units;
  }

  void drawWorkstationChart(float alphaMult) {
    workstationChartDrawCache.clear();
  }

  static void drawCandleChart(
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartCandles(plan, alphaMult);
  }

  /** 绘制模型市场活动量柱；量纲只用于图表比较，不能反向解释为可成交深度。 */
  void drawMarketActivityVolume(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      float alphaMult) {
    long maximum = 0L;
    for (PriceChartProjectedSeriesV1.CandleV1 candle : candles) {
      maximum = Math.max(maximum, candle.volumeUnits());
    }
    if (maximum <= 0L) {
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, candles.size());
    float plotStart = chartX;
    float barWidth = PriceChartBarGeometryV1.volumeBarWidth(spacing);
    drawLine(chartX, chartBottom, chartX + chartWidth, chartBottom, WORKSTATION_GRID, alphaMult);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_QUADS);
    for (int direction : CANDLE_BATCH_DIRECTIONS) {
      Color color = directionColor(direction);
      GL11.glColor4f(
          color.getRed() / 255f,
          color.getGreen() / 255f,
          color.getBlue() / 255f,
          alphaMult * 0.72f);
      for (int index = 0; index < candles.size(); index++) {
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle.volumeUnits() <= 0L || candleDirection(candles, index) != direction) {
          continue;
        }
        float x = PriceChartBarGeometryV1.centerX(plotStart, chartWidth, candles.size(), index);
        float barHeight = Math.max(1f, chartHeight * candle.volumeUnits() / (float) maximum);
        GL11.glVertex2f(x - barWidth / 2f, chartBottom);
        GL11.glVertex2f(x + barWidth / 2f, chartBottom);
        GL11.glVertex2f(x + barWidth / 2f, chartBottom + barHeight);
        GL11.glVertex2f(x - barWidth / 2f, chartBottom + barHeight);
      }
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 蜡烛实体为十字且开盘等于收盘时，使用相对上一收盘的日间方向着色。 该方向不修改 OHLC，只为真实日间变化提供可辨认的涨跌语义。 */
  static int candleDirection(List<PriceChartProjectedSeriesV1.CandleV1> candles, int index) {
    PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
    int direct = Long.compare(candle.close(), candle.open());
    if (direct != 0 || index <= 0) {
      return direct;
    }
    return Long.compare(candle.close(), candles.get(index - 1).close());
  }

  static void drawMovingAverageChart(
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartMovingAverage(plan.movingAverage5, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage10, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage20, alphaMult);
  }

  /** 按蜡烛索引顺序预计算一个方向的影线与实体顶点，稳态不再逐蜡烛计算坐标。 */
  static WorkstationCandleGeometryV1 buildWorkstationCandleGeometry(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int direction,
      float absoluteX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span) {
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles = candles;
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, candles.size());
    float bodyWidth = PriceChartBarGeometryV1.candleBodyWidth(spacing);
    int count = 0;
    for (int index = 0; index < candles.size(); index++) {
      if (candleDirection(candles, index) == direction) {
        count++;
      }
    }
    float[] wicks = new float[count * 4];
    float[] bodies = new float[count * 16];
    int wickOffset = 0;
    int bodyOffset = 0;
    for (int index = 0; index < candles.size(); index++) {
      if (candleDirection(candles, index) != direction) {
        continue;
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      float x =
          PriceChartBarGeometryV1.centerX(absoluteX, chartWidth, visibleCandles.size(), index);
      float highY = chartY(candle.high(), chartBottom, chartHeight, minimum, span);
      float lowY = chartY(candle.low(), chartBottom, chartHeight, minimum, span);
      wicks[wickOffset++] = x;
      wicks[wickOffset++] = lowY;
      wicks[wickOffset++] = x;
      wicks[wickOffset++] = highY;
      float openY = chartY(candle.open(), chartBottom, chartHeight, minimum, span);
      float closeY = chartY(candle.close(), chartBottom, chartHeight, minimum, span);
      float actualBottom = Math.min(openY, closeY);
      float actualHeight = Math.abs(openY - closeY);
      // 最小可见高度围绕真实开收中点扩展，不能只向上补足，否则下跌蜡烛会被画成上涨形状。
      float bodyHeight = Math.max(3f, actualHeight);
      float bodyBottom =
          actualHeight >= 3f
              ? actualBottom
              : Math.max(chartBottom, (openY + closeY) * 0.5f - bodyHeight * 0.5f);
      bodyBottom =
          Math.max(chartBottom, Math.min(chartBottom + chartHeight - bodyHeight, bodyBottom));
      float left = x - bodyWidth / 2f;
      float right = left + bodyWidth;
      bodies[bodyOffset++] = left;
      bodies[bodyOffset++] = bodyBottom;
      bodies[bodyOffset++] = right;
      bodies[bodyOffset++] = bodyBottom;
      bodies[bodyOffset++] = right;
      bodies[bodyOffset++] = bodyBottom + bodyHeight;
      bodies[bodyOffset++] = left;
      bodies[bodyOffset++] = bodyBottom + bodyHeight;
    }
    return new WorkstationCandleGeometryV1(wicks, bodies);
  }

  /** 把均线连续区间压成单份顶点与段长，缺失区间保持断线。 */
  static WorkstationMovingAverageGeometryV1 buildWorkstationMovingAverageGeometry(
      List<OptionalLong> average,
      int size,
      int rgb,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span) {
    int presentCount = 0;
    int runCount = 0;
    boolean inRun = false;
    for (int index = 0; index < average.size(); index++) {
      if (average.get(index).isPresent()) {
        presentCount++;
        if (!inRun) {
          runCount++;
          inRun = true;
        }
      } else {
        inRun = false;
      }
    }
    float[] vertices = new float[presentCount * 2];
    int[] runLengths = new int[runCount];
    int vertexOffset = 0;
    int runIndex = -1;
    int runLength = 0;
    for (int index = 0; index < average.size(); index++) {
      if (!average.get(index).isPresent()) {
        if (runLength > 0) {
          runLengths[runIndex] = runLength;
          runLength = 0;
        }
        continue;
      }
      if (runLength == 0) {
        runIndex++;
      }
      float x = PriceChartBarGeometryV1.centerX(chartX, chartWidth, size, index);
      float normalized =
          span == 0L ? 0.5f : (average.get(index).getAsLong() - minimum) / (float) span;
      vertices[vertexOffset++] = x;
      vertices[vertexOffset++] = chartBottom + chartHeight * normalized;
      runLength++;
    }
    if (runLength > 0) {
      runLengths[runIndex] = runLength;
    }
    return new WorkstationMovingAverageGeometryV1(rgb, vertices, runLengths);
  }

  void drawTechnicalIndicator(
      PriceChartRenderSeriesV1 series,
      PriceChartIndicatorV1 indicator,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    if (indicator == PriceChartIndicatorV1.NONE || visibleCount <= 0) {
      return;
    }
    if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
      drawMacd(
          series.macd(),
          chartX,
          chartBottom,
          chartWidth,
          chartHeight,
          visibleStart,
          visibleCount,
          alphaMult);
    } else if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
      drawKdj(
          series.kdj(),
          chartX,
          chartBottom,
          chartWidth,
          chartHeight,
          visibleStart,
          visibleCount,
          alphaMult);
    }
  }

  void drawMacd(
      PriceChartTechnicalIndicatorsV1.MacdSeries series,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    int end = Math.min(series.dif().size(), visibleStart + visibleCount);
    long maximum = 1L;
    for (int index = visibleStart; index < end; index++) {
      maximum = Math.max(maximum, Math.abs(series.dif().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.dea().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.histogram().get(index).orElse(0L)));
    }
    float zeroY = chartBottom + chartHeight * 0.5f;
    drawLine(chartX, zeroY, chartX + chartWidth, zeroY, WORKSTATION_GRID, alphaMult);
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, visibleCount);
    float barWidth = Math.max(1f, Math.min(6f, spacing * 0.55f));
    for (int offset = 0; offset < visibleCount; offset++) {
      int index = visibleStart + offset;
      if (index >= end || !series.histogram().get(index).isPresent()) {
        continue;
      }
      long value = series.histogram().get(index).getAsLong();
      float y = chartBottom + chartHeight * (0.5f - value / (2f * maximum));
      float x = PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCount, offset);
      Color color = value >= 0L ? session().directionUp : session().directionDown;
      drawFilledRect(
          x - barWidth / 2f,
          Math.min(y, zeroY),
          barWidth,
          Math.max(1f, Math.abs(zeroY - y)),
          color,
          alphaMult * 0.72f);
    }
    drawOptionalSeries(
        series.dif(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        maximum,
        true,
        WORKSTATION_MA5,
        alphaMult);
    drawOptionalSeries(
        series.dea(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        maximum,
        true,
        WORKSTATION_MA10,
        alphaMult);
  }

  static void drawKdj(
      PriceChartTechnicalIndicatorsV1.KdjSeries series,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    for (int level = 0; level <= 2; level++) {
      float y = chartBottom + chartHeight * level / 2f;
      drawLine(chartX, y, chartX + chartWidth, y, WORKSTATION_GRID, alphaMult);
    }
    drawOptionalSeries(
        series.k(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA5,
        alphaMult);
    drawOptionalSeries(
        series.d(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA10,
        alphaMult);
    drawOptionalSeries(
        series.j(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA20,
        alphaMult);
  }

  static void drawOptionalSeries(
      List<OptionalLong> values,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      long maximum,
      boolean signed,
      Color color,
      float alphaMult) {
    int end = Math.min(values.size(), visibleStart + visibleCount);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    // 图表网格和普通参考线必须显式恢复一像素线宽，不能继承趋势线的 2px 状态。
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
    GL11.glLineWidth(runtimeLineWidth(1.3f));
    boolean drawing = false;
    for (int index = visibleStart; index < end; index++) {
      if (!values.get(index).isPresent()) {
        if (drawing) {
          GL11.glEnd();
          drawing = false;
        }
        continue;
      }
      if (!drawing) {
        GL11.glBegin(GL11.GL_LINE_STRIP);
        drawing = true;
      }
      float normalized;
      if (signed) {
        normalized =
            0.5f
                + Math.max(-1f, Math.min(1f, values.get(index).getAsLong() / (float) maximum))
                    * 0.5f;
      } else {
        normalized = Math.max(0f, Math.min(1f, values.get(index).getAsLong() / (float) maximum));
      }
      GL11.glVertex2f(
          PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCount, index - visibleStart),
          chartBottom + chartHeight * normalized);
    }
    if (drawing) {
      GL11.glEnd();
    }
    GL11.glPopAttrib();
  }

  void pollChartPointerInput() {
    session().chartDragActive = false;
    session().chartCrosshairVisible = false;
  }

  void updateChartHoverData(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, float mouseX, float mouseY) {
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(candles);
    float xRatio =
        Math.max(0f, Math.min(1f, (mouseX - lastChartDrawX) / Math.max(1f, lastChartDrawWidth)));
    if (session().chartMode == ChartMode.LINE) {
      int index =
          Math.min(
              visibleCandles.size() - 1,
              Math.round(xRatio * Math.max(0, visibleCandles.size() - 1)));
      session().chartHoveredCandleIndex = index;
      long value = visibleCandles.get(index).close();
      session().chartHoverOpenRaw = value;
      session().chartHoverHighRaw = value;
      session().chartHoverLowRaw = value;
      session().chartHoverCloseRaw = value;
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(lastChartDrawWidth, visibleCandles.size());
    float plotStart = lastChartDrawX;
    if (mouseX < plotStart) {
      session().chartHoveredCandleIndex = -1;
      return;
    }
    int index =
        Math.min(
            visibleCandles.size() - 1,
            (int) Math.floor((mouseX - plotStart) / Math.max(1f, spacing)));
    PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(Math.max(0, index));
    session().chartHoveredCandleIndex = index;
    session().chartHoverOpenRaw = candle.open();
    session().chartHoverHighRaw = candle.high();
    session().chartHoverLowRaw = candle.low();
    session().chartHoverCloseRaw = candle.close();
  }

  /** 在真实蜡烛桶上绘制公开事件三角；事件压力不参与价格或订单计算。 */
  void drawChartEventMarkers(
      CommittedSnapshotV1 snapshot,
      String instrumentId,
      int startIndex,
      int endExclusive,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      float chartX,
      float chartBottom,
      float chartTop,
      float chartWidth,
      long minimum,
      long span,
      float alphaMult) {
    if (visibleCandles.isEmpty()) {
      return;
    }
    if (session().chartEventSnapshot != snapshot
        || !Objects.equals(session().chartEventInstrumentId, instrumentId)
        || session().chartEventPeriod != session().chartPeriod
        || session().chartEventStartIndex != startIndex
        || session().chartEventEndExclusive != endExclusive) {
      session().chartEventSnapshot = snapshot;
      session().chartEventInstrumentId = instrumentId;
      session().chartEventPeriod = session().chartPeriod;
      session().chartEventStartIndex = startIndex;
      session().chartEventEndExclusive = endExclusive;
      session().chartEventMarkerCache =
          PriceChartEventMarkerProjectionV1.project(
              visibleCandles, session().chartEventInputs(snapshot, instrumentId));
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_TRIANGLES);
    for (PriceChartEventMarkerProjectionV1.MarkerV1 marker : session().chartEventMarkerCache) {
      if (marker.candleIndex() < 0 || marker.candleIndex() >= visibleCandles.size()) {
        continue;
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(marker.candleIndex());
      float x =
          PriceChartBarGeometryV1.centerX(
              chartX, chartWidth, visibleCandles.size(), marker.candleIndex());
      float highY = chartY(candle.high(), chartBottom, chartTop - chartBottom, minimum, span);
      float centerY = Math.min(chartTop - 7f, highY + 8f);
      float halfWidth = marker.count() > 1 ? 4.5f : 3.5f;
      Color color =
          marker.netPressureBps() > 0L
              ? session().directionBuy
              : marker.netPressureBps() < 0L ? session().directionSell : WORKSTATION_ACCENT;
      GL11.glColor4f(
          color.getRed() / 255f,
          color.getGreen() / 255f,
          color.getBlue() / 255f,
          alphaMult * 0.92f);
      GL11.glVertex2f(x, centerY + 5f);
      GL11.glVertex2f(x - halfWidth, centerY - 3f);
      GL11.glVertex2f(x + halfWidth, centerY - 3f);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  void drawChartOverlays(
      CommittedSnapshotV1 snapshot,
      String instrumentId,
      long currentTick,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span,
      float alphaMult) {
    if (session().chartOverlaySnapshot != snapshot
        || !Objects.equals(session().chartOverlayInstrumentId, instrumentId)
        || session().chartOverlayPointCount != visibleCandles.size()
        || session().chartOverlayTick != currentTick
        || session().chartOverlayPeriod != session().chartPeriod) {
      Optional<FillStagedCommitMarketStateV1> market =
          TradingTerminalSessionController.marketForInstrument(snapshot, instrumentId);
      long currentDayId = market.map(value -> value.snapshot().dayId()).orElse(-1L);
      session().chartOverlaySnapshot = snapshot;
      session().chartOverlayInstrumentId = instrumentId;
      session().chartOverlayPointCount = visibleCandles.size();
      session().chartOverlayTick = currentTick;
      session().chartOverlayPeriod = session().chartPeriod;
      session().chartOverlayCache =
          currentDayId < 0L
              ? Collections.<PriceChartOverlayProjectionV1.OverlayV1>emptyList()
              : PriceChartOverlayProjectionV1.project(
                  instrumentId,
                  currentDayId,
                  currentTick,
                  session().chartOverlayInputs(snapshot, instrumentId));
    }
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays = session().chartOverlayCache;
    for (PriceChartOverlayProjectionV1.OverlayV1 overlay : overlays) {
      long rawPrice = overlay.priceRaw();
      if (rawPrice < minimum || rawPrice > minimum + span) {
        continue;
      }
      float y = chartY(rawPrice, chartBottom, chartHeight, minimum, span);
      Color color = chartOverlayColor(overlay.kind());
      if (overlay.kind().marker()) {
        int candleIndex =
            TradingTerminalSessionController.markerCandleIndex(visibleCandles, overlay);
        if (candleIndex < 0) {
          continue;
        }
        float x =
            PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCandles.size(), candleIndex);
        float markerCenterY =
            Math.max(chartBottom + 9f, Math.min(chartBottom + chartHeight - 9f, y));
        drawChartTradeMarker(
            TradingTerminalSessionController.chartFillMarkerCode(overlay.kind()),
            x,
            markerCenterY,
            color,
            alphaMult);
      } else if (overlay.kind() == PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE) {
        drawGradientDashedHorizontalLine(
            chartX, y, chartX + chartWidth, alphaMult, span <= Price.SCALE / 100L);
      } else {
        drawChartOverlayLine(overlay.kind(), chartX, y, chartWidth, color, alphaMult);
        drawChartOverlayCode(
            TradingTerminalSessionController.chartOverlayCode(overlay.kind()),
            chartX + chartWidth - 29f,
            Math.min(chartBottom + chartHeight - 7f, y + 2f),
            color,
            alphaMult);
      }
    }
  }

  Color chartOverlayColor(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case CURRENT_PRICE:
        return WORKSTATION_ACCENT;
      case POSITION_COST:
        return WORKSTATION_INFO;
      case LIQUIDATION:
      case RISK_FILL:
      case LIMIT_SELL:
      case SELL_FILL:
        return session().directionSell;
      case DO_T:
        return WORKSTATION_ACCENT;
      case STOP_TRIGGER:
        return WORKSTATION_WARM;
      case TAKE_PROFIT:
      case LIMIT_BUY:
      case BUY_FILL:
        return session().directionBuy;
      default:
        throw new AssertionError("unreachable chart overlay kind");
    }
  }

  static void drawChartOverlayLine(
      PriceChartOverlayProjectionV1.Kind kind,
      float chartX,
      float y,
      float chartWidth,
      Color color,
      float alphaMult) {
    boolean dashed =
        kind == PriceChartOverlayProjectionV1.Kind.LIQUIDATION
            || kind == PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
            || kind == PriceChartOverlayProjectionV1.Kind.TAKE_PROFIT;
    if (!dashed) {
      drawLine(chartX, y, chartX + chartWidth, y, color, alphaMult * 0.82f);
      return;
    }
    float dash = 7f;
    float gap = 4f;
    for (float x = chartX; x < chartX + chartWidth; x += dash + gap) {
      drawLine(x, y, Math.min(chartX + chartWidth, x + dash), y, color, alphaMult * 0.92f);
    }
  }

  void drawChartOverlayCode(String code, float x, float y, Color color, float alphaMult) {
    if (code == null || code.isEmpty()) {
      return;
    }
    StarsectorBitmapFontV1 font = StarsectorBitmapFontV1.load("small_fonts8");
    if (font == null) {
      return;
    }
    StarsectorUiRenderContext renderContext = renderContext(alphaMult);
    font.drawLine(
        renderContext,
        code,
        UiRect.hostBounds(x, y, Math.max(1f, font.measureWidth(code)), 10f),
        color,
        clamp01(alphaMult) * 0.9f,
        UiTextAlignment.LEFT);
  }

  /** 成交标记使用独立的实心圆角底，不依赖字体图集是否成功加载。 */
  void drawChartTradeMarker(
      String code, float centerX, float centerY, Color color, float alphaMult) {
    float size = 16f;
    float left = centerX - size * 0.5f;
    float bottom = centerY - size * 0.5f;
    drawFilledRoundedRect(
        left - 1.5f, bottom - 2.5f, size + 3f, size + 3f, 5f, Color.BLACK, alphaMult * 0.52f);
    drawFilledRoundedRect(left, bottom, size, size, 4f, color, alphaMult * 0.96f);
    drawChartMarkerGlyph(code, left + 4f, bottom + 4f, alphaMult);
  }

  /** 以 1.6px 黑色线段绘制 B/S/T，避免小字体纹理缺失时标记再次不可见。 */
  static void drawChartMarkerGlyph(String code, float x, float y, float alphaMult) {
    if (code == null || code.isEmpty()) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1.6f));
    setLineColor(Color.BLACK, alphaMult);
    GL11.glBegin(GL11.GL_LINES);
    char glyph = Character.toUpperCase(code.charAt(0));
    if (glyph == 'B') {
      GL11.glVertex2f(x, y);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x + 6f, y + 8f);
      GL11.glVertex2f(x + 6f, y + 8f);
      GL11.glVertex2f(x + 7f, y + 7f);
      GL11.glVertex2f(x + 7f, y + 7f);
      GL11.glVertex2f(x + 7f, y + 5f);
      GL11.glVertex2f(x + 7f, y + 5f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 7f, y + 3f);
      GL11.glVertex2f(x + 7f, y + 3f);
      GL11.glVertex2f(x + 7f, y + 1f);
      GL11.glVertex2f(x + 7f, y + 1f);
      GL11.glVertex2f(x + 6f, y);
      GL11.glVertex2f(x + 6f, y);
      GL11.glVertex2f(x, y);
    } else if (glyph == 'S') {
      GL11.glVertex2f(x + 7f, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x + 7f, y + 4f);
      GL11.glVertex2f(x + 7f, y + 4f);
      GL11.glVertex2f(x + 7f, y);
      GL11.glVertex2f(x + 7f, y);
      GL11.glVertex2f(x, y);
    } else {
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x + 8f, y + 8f);
      GL11.glVertex2f(x + 4f, y + 8f);
      GL11.glVertex2f(x + 4f, y);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  void refreshChartIndicatorLegendLabel() {
    if (chartIndicatorLegendLabel == null) {
      return;
    }
    String text = session().chartIndicatorLegendText();
    if (!text.equals(chartIndicatorLegendLabel.getText())) {
      chartIndicatorLegendLabel.setText(text);
    }
  }

  void refreshChartReadoutLabel() {
    if (chartReadoutLabel == null || !session().displaySnapshot().isPresent()) {
      return;
    }
    String text = session().chartReadoutText();
    if (!text.equals(chartReadoutLabel.getText())) {
      chartReadoutLabel.setText(text);
    }
  }

  void refreshChartAxisLabels() {
    if (chartAxisLabels.isEmpty()
        || !session().displaySnapshot().isPresent()
        || session().workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session().currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(allCandles);
    List<PriceChartAxisModelV1.AxisTickV1> ticks = session().visibleChartAxisTicks(visibleCandles);
    int count = Math.min(chartAxisLabels.size(), ticks.size());
    for (int index = 0; index < count; index++) {
      String text = TradingTerminalSessionController.chartAxisText(ticks.get(index));
      LabelAPI label = chartAxisLabels.get(index);
      if (!text.equals(label.getText())) {
        label.setText(text);
      }
    }
  }

  /** 可见窗口或缩放变化时同步右侧价格锚点，避免网格已经变化而文字仍停在旧范围。 */
  void refreshChartPriceAxisLabels() {
    if (chartPriceAxisLabels.size() != 3
        || !session().displaySnapshot().isPresent()
        || session().workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session().currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, allCandles.size());
    PriceChartRenderSeriesV1 series = session().chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 range = session().chartPriceRange(series);
    long minimum = range.minimum();
    long maximum = range.maximum();
    String[] values = {
      TradingTerminalSessionController.priceText(Price.ofRaw(maximum)),
      TradingTerminalSessionController.priceText(Price.ofRaw(minimum + (maximum - minimum) / 2L)),
      TradingTerminalSessionController.priceText(Price.ofRaw(minimum))
    };
    for (int index = 0; index < values.length; index++) {
      LabelAPI label = chartPriceAxisLabels.get(index);
      if (!values[index].equals(label.getText())) {
        label.setText(values[index]);
      }
    }
  }

  static float chartY(long value, float chartBottom, float chartHeight, long minimum, long span) {
    float normalized = span == 0L ? 0.5f : (value - minimum) / (float) span;
    return chartBottom + chartHeight * normalized;
  }

  static void drawFilledRect(
      float x, float y, float width, float height, Color color, float alphaMult) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glColor4f(
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        (color.getAlpha() / 255f) * alphaMult);
    GL11.glRectf(x, y, x + width, y + height);
    GL11.glPopAttrib();
  }

  /** 用三角扇绘制凸圆角矩形，避免成交标记退化为难以辨认的单像素字形。 */
  static void drawFilledRoundedRect(
      float x, float y, float width, float height, float radius, Color color, float alphaMult) {
    float safeWidth = Math.max(1f, width);
    float safeHeight = Math.max(1f, height);
    float safeRadius = Math.max(0f, Math.min(radius, Math.min(safeWidth, safeHeight) * 0.5f));
    if (color == null) {
      return;
    }
    if (safeRadius <= 0f) {
      drawFilledRect(x, y, safeWidth, safeHeight, color, alphaMult);
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setFillColor(color, alphaMult);
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    GL11.glVertex2f(x + safeWidth * 0.5f, y + safeHeight * 0.5f);
    // 圆角分段随半径自适应，最多 24 段；交易标记、圆点和按钮边缘不再出现明显折角。
    drawRoundedCornerVertices(x + safeWidth - safeRadius, y + safeRadius, safeRadius, -90f, 0f);
    drawRoundedCornerVertices(
        x + safeWidth - safeRadius, y + safeHeight - safeRadius, safeRadius, 0f, 90f);
    drawRoundedCornerVertices(x + safeRadius, y + safeHeight - safeRadius, safeRadius, 90f, 180f);
    drawRoundedCornerVertices(x + safeRadius, y + safeRadius, safeRadius, 180f, 270f);
    // 圆角交易标记同样使用开放轮廓；补回首顶点，避免最后一枚扇形缺失后在左上角留下斜裂。
    GL11.glVertex2f(x + safeWidth - safeRadius, y);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  static void drawRoundedCornerVertices(
      float centerX, float centerY, float radius, float startDegrees, float endDegrees) {
    int segments = Math.max(6, Math.min(24, (int) Math.ceil(Math.max(0f, radius) * 1.1f)));
    for (int index = 0; index <= segments; index++) {
      double angle = Math.toRadians(startDegrees + (endDegrees - startDegrees) * index / segments);
      GL11.glVertex2f(
          centerX + (float) Math.cos(angle) * radius, centerY + (float) Math.sin(angle) * radius);
    }
  }

  static void drawLine(float x1, float y1, float x2, float y2, Color color, float alphaMult) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
    GL11.glBegin(GL11.GL_LINES);
    GL11.glVertex2f(x1, y1);
    GL11.glVertex2f(x2, y2);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 最新价覆盖线使用 1px 黄红渐变虚线；横盘历史降低透明度，避免变成粗重遮挡。 */
  static void drawGradientDashedHorizontalLine(
      float x1, float y, float x2, float alphaMult, boolean flatSeries) {
    if (!Float.isFinite(x1)
        || !Float.isFinite(x2)
        || !Float.isFinite(y)
        || x2 <= x1
        || alphaMult <= 0f) {
      return;
    }
    float alpha = clamp01(alphaMult) * (flatSeries ? 0.42f : 0.78f);
    float width = x2 - x1;
    float dash = 7f;
    float gap = 4f;
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glBegin(GL11.GL_LINES);
    float cursor = x1;
    while (cursor < x2) {
      float end = Math.min(x2, cursor + dash);
      float ratio = clamp01((cursor - x1) / Math.max(1f, width));
      GL11.glColor4f(1f, 0.72f - 0.54f * ratio, 0.18f - 0.02f * ratio, alpha);
      GL11.glVertex2f(cursor, y);
      GL11.glVertex2f(end, y);
      cursor = end + gap;
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  abstract void processInputEvents(List<InputEventAPI> events);

  abstract void recoverFromUiFailure(String operation, Throwable failure);
}
