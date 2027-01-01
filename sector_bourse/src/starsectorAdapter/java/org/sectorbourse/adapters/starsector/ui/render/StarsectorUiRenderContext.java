/*
 * 职责：把框架的逻辑绘制命令转换为 Starsector 的逻辑坐标、OpenGL 矩形和 SpriteAPI 调用。
 * 边界：不解析业务状态、不持有订单或账本；所有资源由宿主路径或 Global 设置提供。
 * 线程/生命周期：只在战役 UI 主线程的 render/renderBelow 调用，不能在后台线程持有上下文。
 * 资源缓存：纹理句柄与尺寸属于进程资源缓存；字体绘制失败去重属于当前 Campaign。
 * 热路径：嵌套裁剪只在最外层保存一次 GL scissor 状态，颜色直接按 ARGB 位运算拆分，
 * 屏幕缩放每个渲染上下文最多读取一次。
 * 最近修改：2027-01-01。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.awt.Color;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiBlendMode;
import org.sectorbourse.adapters.starsector.ui.framework.UiInsets;
import org.sectorbourse.adapters.starsector.ui.framework.UiLogicalFontV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRenderContext;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTexture;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.UiRingArcGeometryV1;

/** Starsector 的框架绘制后端。 */
public final class StarsectorUiRenderContext implements UiRenderContext {
  private static final Logger LOG = Logger.getLogger(StarsectorUiRenderContext.class);
  // 每个 retained 画布持有独立上下文；帧首通过 resetForFrame 切换宿主位置并清空单帧栈，
  // 因此这些绑定字段只需保留在同一个主线程对象中，不能在帧内并发复用。
  private PositionAPI position;
  private float alphaMult;
  private UiTheme theme;
  private float contentScale;
  // 纹理句柄属于宿主进程缓存；上下文仍只承载单帧裁剪和透明度栈。
  private static final Map<String, SpriteAPI> SPRITES = new HashMap<String, SpriteAPI>();
  private static final Map<String, float[]> SPRITE_SIZES = new HashMap<String, float[]>();
  // 每象限最多 36 段；大圆角按半径 1.4 倍加采样，避免 64px 舷窗和弹窗边缘出现可见折线。
  private static final int MAX_ROUNDED_ARC_STEPS = 36;
  private static final ArcUnit[] ARC_UNITS = buildArcUnits();
  private static final int SPRITE_STATE_MASK =
      GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT | GL11.GL_TEXTURE_BIT;
  private final Deque<UiRect> clips = new ArrayDeque<UiRect>();
  private boolean scissorCacheValid;
  private int scissorX;
  private int scissorY;
  private int scissorWidth;
  private int scissorHeight;
  private float[] opacityStack = new float[8];
  private int opacityDepth;
  private boolean screenScaleRead;
  private boolean screenScaleAvailable;
  private float screenScaleMult;
  private final float[] roundedHoleRingVertices =
      new float[TradingWorkstationPortholeV1.RING_VERTEX_FLOATS];
  private final float[] chamferHoleBreakpoints = new float[10];
  // 带孔切角面板的覆盖率内缩结果；复用单帧标量缓冲，避免每个装甲层分配长度 4 的临时数组。
  private final float[] chamferInnerCuts = new float[4];

  /** 创建绑定到当前工作站位置和主题的绘制上下文。 */
  public StarsectorUiRenderContext(PositionAPI position, float alphaMult, UiTheme theme) {
    this(position, alphaMult, theme, 1f);
  }

  /** 创建按固定逻辑母版等比例缩放到宿主区域内的绘制上下文。 */
  public StarsectorUiRenderContext(
      PositionAPI position, float alphaMult, UiTheme theme, float contentScale) {
    resetForFrame(position, alphaMult, theme, contentScale);
  }

  /**
   * 在下一帧开始前复位同一个上下文，复用裁剪栈与透明度数组。
   *
   * <p>宿主主画布和每个 retained 浮层各自持有一个上下文；不同时持有多个 PositionAPI， 也禁止在帧内嵌套 reset，否则会清空父级 draw call 尚未弹出的状态。
   */
  public void resetForFrame(
      PositionAPI position, float alphaMult, UiTheme theme, float contentScale) {
    this.position = Objects.requireNonNull(position, "position");
    this.alphaMult = Math.max(0f, Math.min(1f, alphaMult));
    this.theme = Objects.requireNonNull(theme, "theme");
    if (!Float.isFinite(contentScale) || contentScale <= 0f) {
      throw new IllegalArgumentException("contentScale must be finite and positive");
    }
    this.contentScale = contentScale;
    clips.clear();
    opacityDepth = 0;
    scissorCacheValid = false;
    screenScaleRead = false;
    screenScaleAvailable = false;
    screenScaleMult = 1f;
  }

  @Override
  public UiTheme theme() {
    return theme;
  }

  /**
   * 返回当前字体在实机 BMFont 图集中的真实视觉行高。
   *
   * <p>布局阶段依靠该值给中文上下探出部分留出高度；字体资源不可用时退回共享逻辑字号预算， 让错误路径仍保持稳定布局，而不是把文字压进一个会裁剪的名义行槽。
   */
  @Override
  public int lineHeight(String fontKey) {
    StarsectorBitmapFontV1 font = StarsectorBitmapFontV1.load(fontKey);
    return font == null ? UiLogicalFontV1.visualLineHeight(fontKey) : font.scaledLineHeight();
  }

  @Override
  public float textWidth(String text, String fontKey) {
    StarsectorBitmapFontV1 font = StarsectorBitmapFontV1.loadForText(fontKey, text);
    return font == null ? UiRenderContext.super.textWidth(text, fontKey) : font.measureWidth(text);
  }

  @Override
  public void drawText(
      String text,
      UiRect bounds,
      String fontKey,
      int argb,
      float opacity,
      UiTextAlignment alignment) {
    StarsectorBitmapFontV1 font = StarsectorBitmapFontV1.loadForText(fontKey, text);
    if (font == null) {
      return;
    }
    try {
      font.drawLine(this, text, bounds, argb, opacity, alignment);
    } catch (RuntimeException | LinkageError failure) {
      if (markFontDrawFailureLogged()) {
        SectorBourseDiagnosticLog.warnWithReason(
            LOG, "SXB-UI-FONT-DRAW", "retained bitmap font draw", failure);
      }
    }
  }

  private static boolean markFontDrawFailureLogged() {
    StarsectorCampaignDiagnosticsV1 diagnostics =
        SectorBourseModPlugin.currentCampaignDiagnostics();
    return diagnostics == null || diagnostics.claimDiagnosticOnce("ui.font.draw.failure");
  }

  @Override
  public void fill(UiRect bounds, int argb, float opacity) {
    if (bounds == null || !bounds.isPositive()) {
      return;
    }
    fillHostRect(bounds.x(), bounds.y(), bounds.width(), bounds.height(), argb, opacity);
  }

  @Override
  public void fillBatch(List<UiRect> bounds, int argb, float opacity) {
    if (bounds == null || bounds.isEmpty()) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setColor(argb, opacity);
    GL11.glBegin(GL11.GL_QUADS);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    for (UiRect rect : bounds) {
      if (rect == null || !rect.isPositive()) {
        continue;
      }
      float left = originX + rect.x() * contentScale;
      float bottom = originTop - (rect.y() + rect.height()) * contentScale;
      float right = left + rect.width() * contentScale;
      float top = bottom + rect.height() * contentScale;
      GL11.glVertex2f(left, bottom);
      GL11.glVertex2f(right, bottom);
      GL11.glVertex2f(right, top);
      GL11.glVertex2f(left, top);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  @Override
  public void fillRounded(UiRect bounds, float radius, int argb, float opacity) {
    drawRoundedGeometry(bounds, radius, argb, opacity, 1f, true);
  }

  /**
   * 用闭合三角形带绘制“圆角外轮廓减圆角内孔”的面板。
   *
   * <p>订单页等多舷窗面板必须在真实 GL 中也保持圆角开孔；矩形裁剪会在孔的四角留下 壳层暗角。几何直接复用 {@link
   * TradingWorkstationPortholeV1#writeRingVertices}，写入 固定复用缓冲，不在每帧分配集合。内孔无效或越出外轮廓时退化为完整圆角面板。
   */
  @Override
  public void fillRoundedWithHole(
      UiRect outerBounds,
      float outerRadius,
      UiRect holeBounds,
      float holeRadius,
      int argb,
      float opacity) {
    if (outerBounds == null
        || !outerBounds.isPositive()
        || !(opacity > 0f)
        || holeBounds == null
        || !holeBounds.isPositive()
        || holeBounds.x() < outerBounds.x()
        || holeBounds.y() < outerBounds.y()
        || holeBounds.right() > outerBounds.right()
        || holeBounds.bottom() > outerBounds.bottom()
        || holeBounds.width() >= outerBounds.width()
        || holeBounds.height() >= outerBounds.height()) {
      drawRoundedGeometry(outerBounds, outerRadius, argb, opacity, 1f, true);
      return;
    }
    float outerX = outerBounds.x() * contentScale;
    float outerY = outerBounds.y() * contentScale;
    float outerWidth = outerBounds.width() * contentScale;
    float outerHeight = outerBounds.height() * contentScale;
    float scaledOuterRadius =
        Math.max(
            0f, Math.min(outerRadius * contentScale, Math.min(outerWidth, outerHeight) * 0.5f));
    float holeX = holeBounds.x() * contentScale;
    float holeY = holeBounds.y() * contentScale;
    float holeWidth = holeBounds.width() * contentScale;
    float holeHeight = holeBounds.height() * contentScale;
    float scaledHoleRadius =
        Math.max(0f, Math.min(holeRadius * contentScale, Math.min(holeWidth, holeHeight) * 0.5f));
    int floatCount =
        TradingWorkstationPortholeV1.writeRingVertices(
            outerX,
            outerY,
            outerWidth,
            outerHeight,
            scaledOuterRadius,
            holeX,
            holeY,
            holeWidth,
            holeHeight,
            scaledHoleRadius,
            roundedHoleRingVertices);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_COLOR_BUFFER_BIT);
    try {
      disable2dRasterObstructions();
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      setColor(argb, opacity);
      GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
      for (int index = 0; index < floatCount; index += 2) {
        GL11.glVertex2f(
            originX + roundedHoleRingVertices[index],
            originTop - roundedHoleRingVertices[index + 1]);
      }
      GL11.glEnd();
      if (scaledOuterRadius > 0.5f) {
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth(smoothFillContourWidth());
        GL11.glBegin(GL11.GL_LINE_LOOP);
        emitRoundedContour(
            originX,
            originTop,
            outerX,
            outerY,
            outerX + outerWidth,
            outerY + outerHeight,
            scaledOuterRadius);
        GL11.glEnd();
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  /**
   * 用切角外轮廓减圆角内孔绘制真实透明面板。
   *
   * <p>外、内轮廓沿用同一采样数和固定复用缓冲：外侧四角按切角直线插值，内侧舷窗按圆弧采样，随后 用一条三角形带闭合。输入越界或退化时退回完整切角面，不能把异常孔洞画成穿出面板的透明缺口。
   */
  @Override
  public void fillChamferedWithRoundedHole(
      UiRect outerBounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      UiRect holeBounds,
      float holeRadius,
      int argb,
      float opacity) {
    if (outerBounds == null
        || !outerBounds.isPositive()
        || !(opacity > 0f)
        || !validHole(outerBounds, holeBounds)) {
      drawChamferedGeometry(
          outerBounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          argb,
          opacity,
          1f,
          true);
      return;
    }
    float left = outerBounds.x() * contentScale;
    float top = outerBounds.y() * contentScale;
    float width = outerBounds.width() * contentScale;
    float height = outerBounds.height() * contentScale;
    float cutLimit = Math.min(width, height) * 0.48f;
    float topLeft = clampCut(topLeftCut * contentScale, cutLimit);
    float topRight = clampCut(topRightCut * contentScale, cutLimit);
    float bottomRight = clampCut(bottomRightCut * contentScale, cutLimit);
    float bottomLeft = clampCut(bottomLeftCut * contentScale, cutLimit);
    float holeX = holeBounds.x() * contentScale;
    float holeY = holeBounds.y() * contentScale;
    float holeWidth = holeBounds.width() * contentScale;
    float holeHeight = holeBounds.height() * contentScale;
    float scaledHoleRadius =
        Math.max(0f, Math.min(holeRadius * contentScale, Math.min(holeWidth, holeHeight) * 0.5f));
    float feather = antiAliasFeatherWidth();
    boolean coverage =
        StarsectorChamferCoverageV1.insetCuts(
            width, height, topLeft, topRight, bottomRight, bottomLeft, feather, chamferInnerCuts);
    float ringTopLeft = coverage ? chamferInnerCuts[0] : topLeft;
    float ringTopRight = coverage ? chamferInnerCuts[1] : topRight;
    float ringBottomRight = coverage ? chamferInnerCuts[2] : bottomRight;
    float ringBottomLeft = coverage ? chamferInnerCuts[3] : bottomLeft;
    int floatCount =
        TradingWorkstationPortholeV1.writeChamferedRingVertices(
            left,
            top,
            width,
            height,
            ringTopLeft,
            ringTopRight,
            ringBottomRight,
            ringBottomLeft,
            holeX,
            holeY,
            holeWidth,
            holeHeight,
            scaledHoleRadius,
            roundedHoleRingVertices);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT
            | GL11.GL_CURRENT_BIT
            | GL11.GL_LINE_BIT
            | GL11.GL_LIGHTING_BIT
            | GL11.GL_COLOR_BUFFER_BIT);
    try {
      disable2dRasterObstructions();
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      setColor(argb, opacity);
      GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
      for (int index = 0; index < floatCount; index += 2) {
        GL11.glVertex2f(
            originX + roundedHoleRingVertices[index],
            originTop - roundedHoleRingVertices[index + 1]);
      }
      GL11.glEnd();
      if (coverage) {
        float red = ((argb >>> 16) & 0xff) / 255f;
        float green = ((argb >>> 8) & 0xff) / 255f;
        float blue = (argb & 0xff) / 255f;
        float alpha = clamp(((argb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity));
        StarsectorChamferCoverageV1.emitFeatherBand(
            originX,
            originTop,
            left,
            top,
            left + width,
            top + height,
            topLeft,
            topRight,
            bottomRight,
            bottomLeft,
            feather,
            red,
            green,
            blue,
            alpha,
            alpha);
      } else if (Math.max(Math.max(topLeft, topRight), Math.max(bottomRight, bottomLeft)) > 0.5f) {
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth(smoothFillContourWidth());
        GL11.glBegin(GL11.GL_LINE_LOOP);
        emitChamferContour(
            originX,
            originTop,
            left,
            top,
            left + width,
            top + height,
            topLeft,
            topRight,
            bottomRight,
            bottomLeft);
        GL11.glEnd();
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  /**
   * 用切角外轮廓减至多两个矩形安全带绘制透明背板。
   *
   * <p>矩形孔按纵坐标切成有限水平带，每带用切角外轮廓的左右边界与有效孔区间相减，再以三角形直接 提交；全过程复用固定断点数组，不在每帧分配多边形集合。只有一个有效孔时直接转入单孔三角带，
   * 没有有效孔时退回完整切角面。
   */
  @Override
  public void fillChamferedWithRectHoles(
      UiRect outerBounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      UiRect firstHole,
      UiRect secondHole,
      int argb,
      float opacity) {
    boolean firstValid = validHole(outerBounds, firstHole);
    boolean secondValid = validHole(outerBounds, secondHole);
    if (!firstValid && !secondValid) {
      drawChamferedGeometry(
          outerBounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          argb,
          opacity,
          1f,
          true);
      return;
    }
    if (firstValid != secondValid) {
      fillChamferedWithRoundedHole(
          outerBounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          firstValid ? firstHole : secondHole,
          0f,
          argb,
          opacity);
      return;
    }
    if (secondHole.x() < firstHole.x()) {
      UiRect swap = firstHole;
      firstHole = secondHole;
      secondHole = swap;
    }
    float left = outerBounds.x() * contentScale;
    float top = outerBounds.y() * contentScale;
    float right = outerBounds.right() * contentScale;
    float bottom = outerBounds.bottom() * contentScale;
    float cutLimit = Math.min(right - left, bottom - top) * 0.48f;
    float topLeft = clampCut(topLeftCut * contentScale, cutLimit);
    float topRight = clampCut(topRightCut * contentScale, cutLimit);
    float bottomRight = clampCut(bottomRightCut * contentScale, cutLimit);
    float bottomLeft = clampCut(bottomLeftCut * contentScale, cutLimit);
    float outerTopLeft = topLeft;
    float outerTopRight = topRight;
    float outerBottomRight = bottomRight;
    float outerBottomLeft = bottomLeft;
    float feather = antiAliasFeatherWidth();
    boolean coverage =
        StarsectorChamferCoverageV1.insetCuts(
            right - left,
            bottom - top,
            outerTopLeft,
            outerTopRight,
            outerBottomRight,
            outerBottomLeft,
            feather,
            chamferInnerCuts);
    if (coverage) {
      topLeft = chamferInnerCuts[0];
      topRight = chamferInnerCuts[1];
      bottomRight = chamferInnerCuts[2];
      bottomLeft = chamferInnerCuts[3];
    }
    float firstLeft = firstHole.x() * contentScale;
    float firstTop = firstHole.y() * contentScale;
    float firstRight = firstHole.right() * contentScale;
    float firstBottom = firstHole.bottom() * contentScale;
    float secondLeft = secondHole.x() * contentScale;
    float secondTop = secondHole.y() * contentScale;
    float secondRight = secondHole.right() * contentScale;
    float secondBottom = secondHole.bottom() * contentScale;
    int breakpointCount = 0;
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, top, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, top + topLeft, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, top + topRight, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, firstTop, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, firstBottom, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, secondTop, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, secondBottom, top, bottom);
    breakpointCount =
        addChamferBreakpoint(
            chamferHoleBreakpoints, breakpointCount, bottom - bottomRight, top, bottom);
    breakpointCount =
        addChamferBreakpoint(
            chamferHoleBreakpoints, breakpointCount, bottom - bottomLeft, top, bottom);
    breakpointCount =
        addChamferBreakpoint(chamferHoleBreakpoints, breakpointCount, bottom, top, bottom);
    Arrays.sort(chamferHoleBreakpoints, 0, breakpointCount);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT
            | GL11.GL_CURRENT_BIT
            | GL11.GL_LINE_BIT
            | GL11.GL_LIGHTING_BIT
            | GL11.GL_COLOR_BUFFER_BIT);
    try {
      disable2dRasterObstructions();
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_FLAT);
      setColor(argb, opacity);
      GL11.glBegin(GL11.GL_TRIANGLES);
      for (int index = 0; index + 1 < breakpointCount; index++) {
        float upperY = chamferHoleBreakpoints[index];
        float lowerY = chamferHoleBreakpoints[index + 1];
        if (lowerY <= upperY + 0.01f) {
          continue;
        }
        float midY = (upperY + lowerY) * 0.5f;
        float upperLeft = chamferLeftAt(upperY, left, top, bottom, topLeft, bottomLeft);
        float upperRight = chamferRightAt(upperY, right, top, bottom, topRight, bottomRight);
        float lowerLeft = chamferLeftAt(lowerY, left, top, bottom, topLeft, bottomLeft);
        float lowerRight = chamferRightAt(lowerY, right, top, bottom, topRight, bottomRight);
        boolean firstActive = midY > firstTop && midY < firstBottom;
        boolean secondActive = midY > secondTop && midY < secondBottom;
        if (!firstActive && !secondActive) {
          emitChamferTrapezoid(
              originX, originTop, upperLeft, upperRight, upperY, lowerLeft, lowerRight, lowerY);
          continue;
        }
        float intervalLeft;
        float intervalRight;
        float trailingLeft = Float.NaN;
        float trailingRight = Float.NaN;
        if (firstActive && secondActive) {
          if (secondLeft <= firstRight + 0.01f) {
            intervalLeft = firstLeft;
            intervalRight = Math.max(firstRight, secondRight);
          } else {
            intervalLeft = firstLeft;
            intervalRight = firstRight;
            trailingLeft = secondLeft;
            trailingRight = secondRight;
          }
        } else if (firstActive) {
          intervalLeft = firstLeft;
          intervalRight = firstRight;
        } else {
          intervalLeft = secondLeft;
          intervalRight = secondRight;
        }
        emitChamferGap(
            originX,
            originTop,
            upperLeft,
            Math.min(upperRight, Math.max(upperLeft, intervalLeft)),
            upperY,
            lowerLeft,
            Math.min(lowerRight, Math.max(lowerLeft, intervalLeft)),
            lowerY);
        if (!Float.isNaN(trailingLeft)) {
          emitChamferGap(
              originX,
              originTop,
              Math.min(upperRight, Math.max(upperLeft, intervalRight)),
              Math.min(upperRight, Math.max(upperLeft, trailingLeft)),
              upperY,
              Math.min(lowerRight, Math.max(lowerLeft, intervalRight)),
              Math.min(lowerRight, Math.max(lowerLeft, trailingLeft)),
              lowerY);
        }
        float trailingEdgeLeft =
            Float.isNaN(trailingLeft) ? intervalRight : Math.max(intervalRight, trailingRight);
        emitChamferGap(
            originX,
            originTop,
            Math.min(upperRight, Math.max(upperLeft, trailingEdgeLeft)),
            upperRight,
            upperY,
            Math.min(lowerRight, Math.max(lowerLeft, trailingEdgeLeft)),
            lowerRight,
            lowerY);
      }
      GL11.glEnd();
      if (coverage) {
        float red = ((argb >>> 16) & 0xff) / 255f;
        float green = ((argb >>> 8) & 0xff) / 255f;
        float blue = (argb & 0xff) / 255f;
        float alpha = clamp(((argb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity));
        StarsectorChamferCoverageV1.emitFeatherBand(
            originX,
            originTop,
            left,
            top,
            right,
            bottom,
            outerTopLeft,
            outerTopRight,
            outerBottomRight,
            outerBottomLeft,
            feather,
            red,
            green,
            blue,
            alpha,
            alpha);
      } else if (Math.max(
              Math.max(outerTopLeft, outerTopRight), Math.max(outerBottomRight, outerBottomLeft))
          > 0.5f) {
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth(smoothFillContourWidth());
        GL11.glBegin(GL11.GL_LINE_LOOP);
        emitChamferContour(
            originX,
            originTop,
            left,
            top,
            right,
            bottom,
            outerTopLeft,
            outerTopRight,
            outerBottomRight,
            outerBottomLeft);
        GL11.glEnd();
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  @Override
  public void fillChamfered(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity) {
    drawChamferedGeometry(
        bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, opacity, 1f, true);
  }

  @Override
  public void fillRingArc(
      float centerX,
      float centerY,
      float innerRadius,
      float outerRadius,
      float startDegrees,
      float sweepDegrees,
      int argb,
      float opacity) {
    if (!Float.isFinite(centerX)
        || !Float.isFinite(centerY)
        || !Float.isFinite(innerRadius)
        || !Float.isFinite(outerRadius)
        || !Float.isFinite(startDegrees)
        || !Float.isFinite(sweepDegrees)
        || outerRadius <= 0f
        || innerRadius < 0f
        || innerRadius >= outerRadius
        || Math.abs(sweepDegrees) < 0.01f) {
      return;
    }
    // 分段数由 API 逻辑半径、宿主内容和屏幕缩放共同决定；固定 7.5° 会让大圆环在高 DPI 下
    // 出现肉眼可见折角，而小圆环又会无谓增加顶点。顶点与后面同色轮廓共用同一组角度。
    int segments = UiRingArcGeometryV1.segmentCount(outerRadius, contentScale, sweepDegrees);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setColor(argb, opacity);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
    for (int index = 0; index <= segments; index++) {
      double radians = Math.toRadians(startDegrees + sweepDegrees * (index / (double) segments));
      float sin = (float) Math.sin(radians);
      float cos = (float) Math.cos(radians);
      vertexForRingPoint(originX, originTop, centerX, centerY, innerRadius, sin, cos);
      vertexForRingPoint(originX, originTop, centerX, centerY, outerRadius, sin, cos);
    }
    GL11.glEnd();
    // 三角带的直边在多边形平滑关闭后仍是硬像素阶梯；沿外弧正向、内弧反向闭合描一条同色
    // 1px 平滑线，只覆盖轮廓像素，不改变扇形面积、颜色或分类数据含义。极小环也至少保留
    // 两个线段端点，避免退化描边把细小资产切片抹掉。
    GL11.glEnable(GL11.GL_LINE_SMOOTH);
    GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
    GL11.glLineWidth(scaledLineWidth(1f));
    GL11.glBegin(GL11.GL_LINE_LOOP);
    for (int index = 0; index <= segments; index++) {
      emitRingContourPoint(
          originX,
          originTop,
          centerX,
          centerY,
          outerRadius,
          contentScale,
          startDegrees + sweepDegrees * (index / (double) segments));
    }
    for (int index = segments; index >= 0; index--) {
      emitRingContourPoint(
          originX,
          originTop,
          centerX,
          centerY,
          innerRadius,
          contentScale,
          startDegrees + sweepDegrees * (index / (double) segments));
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 沿环轮廓发射单个逻辑坐标顶点；角度与填充三角带保持完全一致。 */
  private static void emitRingContourPoint(
      float originX,
      float originTop,
      float centerX,
      float centerY,
      float radius,
      float contentScale,
      double degrees) {
    double radians = Math.toRadians(degrees);
    float sin = (float) Math.sin(radians);
    float cos = (float) Math.cos(radians);
    float localX = centerX + sin * radius;
    float localY = centerY - cos * radius;
    GL11.glVertex2f(originX + localX * contentScale, originTop - localY * contentScale);
  }

  private void vertexForRingPoint(
      float originX,
      float originTop,
      float centerX,
      float centerY,
      float radius,
      float sin,
      float cos) {
    float localX = centerX + sin * radius;
    float localY = centerY - cos * radius;
    GL11.glVertex2f(originX + localX * contentScale, originTop - localY * contentScale);
  }

  @Override
  public void drawLine(
      float x1, float y1, float x2, float y2, int argb, float width, float opacity) {
    if (!Float.isFinite(x1)
        || !Float.isFinite(y1)
        || !Float.isFinite(x2)
        || !Float.isFinite(y2)
        || !Float.isFinite(width)
        || width <= 0f) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glEnable(GL11.GL_LINE_SMOOTH);
    GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
    GL11.glLineWidth(scaledLineWidth(width));
    setColor(argb, opacity);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glBegin(GL11.GL_LINES);
    GL11.glVertex2f(originX + x1 * contentScale, originTop - y1 * contentScale);
    GL11.glVertex2f(originX + x2 * contentScale, originTop - y2 * contentScale);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  @Override
  public void drawLines(List<LineSegment> lines, int argb, float width, float opacity) {
    if (lines == null || lines.isEmpty() || !Float.isFinite(width) || width <= 0f) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glEnable(GL11.GL_LINE_SMOOTH);
    GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
    GL11.glLineWidth(scaledLineWidth(width));
    setColor(argb, opacity);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glBegin(GL11.GL_LINES);
    for (LineSegment line : lines) {
      if (line == null) {
        continue;
      }
      GL11.glVertex2f(originX + line.x1() * contentScale, originTop - line.y1() * contentScale);
      GL11.glVertex2f(originX + line.x2() * contentScale, originTop - line.y2() * contentScale);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /**
   * 使用宿主局部坐标直接填充矩形。
   *
   * <p>低频装饰一次会提交多个 1px 断口；该入口避免为每个断口创建临时 {@link UiRect}。
   */
  public void fillHostRect(float x, float y, float width, float height, int argb, float opacity) {
    if (!Float.isFinite(x)
        || !Float.isFinite(y)
        || !Float.isFinite(width)
        || !Float.isFinite(height)
        || width <= 0f
        || height <= 0f) {
      return;
    }
    fillScreenRect(
        position.getX() + x * contentScale,
        position.getY() + position.getHeight() - (y + height) * contentScale,
        width * contentScale,
        height * contentScale,
        argb,
        opacity);
  }

  private void fillScreenRect(
      float x, float y, float width, float height, int argb, float opacity) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setColor(argb, opacity);
    GL11.glRectf(x, y, x + width, y + height);
    GL11.glPopAttrib();
  }

  @Override
  public void stroke(UiRect bounds, int argb, float borderWidth, float opacity) {
    if (bounds == null || !bounds.isPositive() || borderWidth <= 0f) {
      return;
    }
    ScreenRect screen = screenRect(bounds);
    if (!screen.isPositive()) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glEnable(GL11.GL_LINE_SMOOTH);
    GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
    GL11.glLineWidth(scaledLineWidth(borderWidth));
    setColor(argb, opacity);
    GL11.glBegin(GL11.GL_LINE_LOOP);
    GL11.glVertex2f(screen.x, screen.y);
    GL11.glVertex2f(screen.x, screen.y + screen.height);
    GL11.glVertex2f(screen.x + screen.width, screen.y + screen.height);
    GL11.glVertex2f(screen.x + screen.width, screen.y);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  @Override
  public void strokeRounded(
      UiRect bounds, float radius, int argb, float borderWidth, float opacity) {
    drawRoundedGeometry(bounds, radius, argb, opacity, borderWidth, false);
  }

  @Override
  public void strokeChamfered(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float borderWidth,
      float opacity) {
    drawChamferedGeometry(
        bounds,
        topLeftCut,
        topRightCut,
        bottomRightCut,
        bottomLeftCut,
        argb,
        opacity,
        borderWidth,
        false);
  }

  /**
   * 在逻辑坐标中构造四角切角轮廓并提交给 OpenGL。
   *
   * <p>填充使用三角扇加同色边缘平滑，描边使用闭合折线；所有切角先按边界尺寸夹紧， 因而超小按钮也不会生成自交多边形。坐标转换与圆角路径共用同一局部原点与缩放。
   */
  private void drawChamferedGeometry(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity,
      float borderWidth,
      boolean fill) {
    if (bounds == null
        || !bounds.isPositive()
        || !(opacity > 0f)
        || (!fill && !(borderWidth > 0f))) {
      return;
    }
    float width = bounds.width() * contentScale;
    float height = bounds.height() * contentScale;
    float limit = Math.min(width, height) * 0.48f;
    float tl = clampCut(topLeftCut * contentScale, limit);
    float tr = clampCut(topRightCut * contentScale, limit);
    float br = clampCut(bottomRightCut * contentScale, limit);
    float bl = clampCut(bottomLeftCut * contentScale, limit);
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    float left = bounds.x() * contentScale;
    float top = bounds.y() * contentScale;
    float right = bounds.right() * contentScale;
    float bottom = bounds.bottom() * contentScale;
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_LIGHTING_BIT);
    try {
      disable2dRasterObstructions();
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      if (fill) {
        // 先用覆盖率羽化带覆盖斜切边；只有极小形状不满足羽化几何条件时才回退硬边填充。
        // 羽化带必须画在硬边之前被禁用的路径上，不能与硬三角扇同时提交，否则硬边仍会成为
        // 主导轮廓，放大后呈截图里那种每行一个台阶的锯齿。
        if (!drawAntiAliasedChamferFill(
            originX,
            originTop,
            left,
            top,
            right,
            bottom,
            tl,
            tr,
            br,
            bl,
            antiAliasFeatherWidth(),
            argb,
            opacity)) {
          setColor(argb, opacity);
          GL11.glBegin(GL11.GL_TRIANGLE_FAN);
          GL11.glVertex2f(originX + (left + right) * 0.5f, originTop - (top + bottom) * 0.5f);
          emitChamferContour(originX, originTop, left, top, right, bottom, tl, tr, br, bl);
          // GL_TRIANGLE_FAN 不会隐式闭合首尾顶点；必须再提交一次轮廓首点，
          // 否则中心到左上切角会少一整枚三角面，实机表现为跨组件的白色斜向撕裂。
          emitChamferContourStart(originX, originTop, left, top, tl);
          GL11.glEnd();
          if (Math.max(Math.max(tl, tr), Math.max(br, bl)) > 0.5f) {
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
            GL11.glLineWidth(smoothFillContourWidth());
            GL11.glBegin(GL11.GL_LINE_LOOP);
            emitChamferContour(originX, originTop, left, top, right, bottom, tl, tr, br, bl);
            GL11.glEnd();
          }
        }
      } else {
        setColor(argb, opacity);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth(scaledLineWidth(borderWidth));
        GL11.glBegin(GL11.GL_LINE_LOOP);
        emitChamferContour(originX, originTop, left, top, right, bottom, tl, tr, br, bl);
        GL11.glEnd();
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  /**
   * 把当前上下文的主题色与透明度栈转换为覆盖率原语的 RGBA 输入。
   *
   * <p>真正的顶点提交统一委托 {@link StarsectorChamferCoverageV1}，使 retained 组件和旧版工作台
   * 主面板共享同一覆盖率公式；本方法只在进入原语前合并宿主 {@code alphaMult} 与 opacity 栈， 保持与普通 {@link #setColor(int, float)}
   * 完全相同的透明度语义。
   */
  private boolean drawAntiAliasedChamferFill(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      int argb,
      float opacity) {
    float red = ((argb >>> 16) & 0xff) / 255f;
    float green = ((argb >>> 8) & 0xff) / 255f;
    float blue = (argb & 0xff) / 255f;
    float alpha = clamp(((argb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity));
    return StarsectorChamferCoverageV1.fillUniform(
        originX,
        originTop,
        left,
        top,
        right,
        bottom,
        topLeft,
        topRight,
        bottomRight,
        bottomLeft,
        feather,
        red,
        green,
        blue,
        alpha);
  }

  /** 把逻辑 y 向下的局部顶点转换为屏幕坐标并写入当前渐变批次。 */
  private static void emitFeatherVertex(
      float originX,
      float originTop,
      float localX,
      float localY,
      float red,
      float green,
      float blue,
      float alpha) {
    GL11.glColor4f(red, green, blue, alpha);
    GL11.glVertex2f(originX + localX, originTop - localY);
  }

  private static void emitChamferContour(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft) {
    emitChamferContourStart(originX, originTop, left, top, topLeft);
    chamferVertex(originX, originTop, right - topRight, top);
    chamferVertex(originX, originTop, right, top + topRight);
    chamferVertex(originX, originTop, right, bottom - bottomRight);
    chamferVertex(originX, originTop, right - bottomRight, bottom);
    chamferVertex(originX, originTop, left + bottomLeft, bottom);
    chamferVertex(originX, originTop, left, bottom - bottomLeft);
    chamferVertex(originX, originTop, left, top + topLeft);
  }

  /** 提交切角轮廓的首个顶点；三角扇填充需要再次调用它闭合，线框则依赖 GL_LINE_LOOP 自动闭合。 */
  private static void emitChamferContourStart(
      float originX, float originTop, float left, float top, float topLeft) {
    chamferVertex(originX, originTop, left + topLeft, top);
  }

  private static void chamferVertex(float originX, float originTop, float localX, float localY) {
    GL11.glVertex2f(originX + localX, originTop - localY);
  }

  private static float clampCut(float value, float limit) {
    return Math.max(0f, Math.min(value, Math.max(0f, limit)));
  }

  private static boolean validHole(UiRect outerBounds, UiRect holeBounds) {
    return outerBounds != null
        && outerBounds.isPositive()
        && holeBounds != null
        && holeBounds.isPositive()
        && holeBounds.x() >= outerBounds.x()
        && holeBounds.y() >= outerBounds.y()
        && holeBounds.right() <= outerBounds.right()
        && holeBounds.bottom() <= outerBounds.bottom()
        && holeBounds.width() < outerBounds.width()
        && holeBounds.height() < outerBounds.height();
  }

  private static int addChamferBreakpoint(
      float[] values, int count, float value, float top, float bottom) {
    if (!Float.isFinite(value) || value <= top + 0.01f || value >= bottom - 0.01f) {
      return count;
    }
    for (int index = 0; index < count; index++) {
      if (Math.abs(values[index] - value) <= 0.01f) {
        return count;
      }
    }
    values[count] = value;
    return count + 1;
  }

  private static float chamferLeftAt(
      float y, float left, float top, float bottom, float topLeft, float bottomLeft) {
    if (y < top + topLeft) {
      return left + (top + topLeft - y);
    }
    if (y > bottom - bottomLeft) {
      return left + (y - (bottom - bottomLeft));
    }
    return left;
  }

  private static float chamferRightAt(
      float y, float right, float top, float bottom, float topRight, float bottomRight) {
    if (y < top + topRight) {
      return right - (top + topRight - y);
    }
    if (y > bottom - bottomRight) {
      return right - (y - (bottom - bottomRight));
    }
    return right;
  }

  private static void emitChamferGap(
      float originX,
      float originTop,
      float upperLeft,
      float upperRight,
      float upperY,
      float lowerLeft,
      float lowerRight,
      float lowerY) {
    if (upperRight - upperLeft <= 0.01f || lowerRight - lowerLeft <= 0.01f) {
      return;
    }
    emitChamferTrapezoid(
        originX, originTop, upperLeft, upperRight, upperY, lowerLeft, lowerRight, lowerY);
  }

  private static void emitChamferTrapezoid(
      float originX,
      float originTop,
      float upperLeft,
      float upperRight,
      float upperY,
      float lowerLeft,
      float lowerRight,
      float lowerY) {
    chamferVertex(originX, originTop, upperLeft, upperY);
    chamferVertex(originX, originTop, upperRight, upperY);
    chamferVertex(originX, originTop, lowerRight, lowerY);
    chamferVertex(originX, originTop, upperLeft, upperY);
    chamferVertex(originX, originTop, lowerRight, lowerY);
    chamferVertex(originX, originTop, lowerLeft, lowerY);
  }

  private void drawRoundedGeometry(
      UiRect bounds,
      float requestedRadius,
      int argb,
      float opacity,
      float borderWidth,
      boolean fill) {
    if (bounds == null
        || !bounds.isPositive()
        || !(opacity > 0f)
        || (!fill && !(borderWidth > 0f))) {
      return;
    }
    float width = bounds.width() * contentScale;
    float height = bounds.height() * contentScale;
    float radius =
        Math.max(0f, Math.min(requestedRadius * contentScale, Math.min(width, height) * 0.5f));
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    float left = bounds.x() * contentScale;
    float top = bounds.y() * contentScale;
    float right = bounds.right() * contentScale;
    float bottom = bounds.bottom() * contentScale;
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_LIGHTING_BIT);
    disable2dRasterObstructions();
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    if (fill) {
      // 圆角实心面同样不能依赖“硬三角扇 + 外圈平滑线”；改为外扩/内缩两条同源轮廓之间提交
      // 一条三角形带，用顶点 alpha 生成一个物理像素宽的覆盖率过渡。极小半径走旧路径即可，
      // 因为单个像素内的圆角差异不可辨，避免退化控制点把矩形变成负数宽度。
      if (!drawAntiAliasedRoundedFill(
          originX,
          originTop,
          left,
          top,
          right,
          bottom,
          radius,
          antiAliasFeatherWidth(),
          argb,
          opacity)) {
        setColor(argb, opacity);
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        GL11.glVertex2f(originX + (left + right) * 0.5f, originTop - (top + bottom) * 0.5f);
        emitRoundedContour(originX, originTop, left, top, right, bottom, radius);
        // 与切角面相同：补齐首顶点才能覆盖最后一片中心到左上圆角之间的扇形，
        // 不把背景从左上角一路漏到矩形中心。
        emitRoundedContourStart(originX, originTop, left, top, radius);
        GL11.glEnd();
        if (radius > 0.5f) {
          // 仅作为几何退化时的兜底；正常实心圆角由覆盖率带来抗锯齿。
          GL11.glEnable(GL11.GL_LINE_SMOOTH);
          GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
          GL11.glLineWidth(scaledLineWidth(1f));
          GL11.glBegin(GL11.GL_LINE_LOOP);
          emitRoundedContour(originX, originTop, left, top, right, bottom, radius);
          GL11.glEnd();
        }
      }
    } else {
      setColor(argb, opacity);
      GL11.glEnable(GL11.GL_LINE_SMOOTH);
      GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
      GL11.glLineWidth(scaledLineWidth(borderWidth));
      GL11.glBegin(GL11.GL_LINE_LOOP);
      emitRoundedContour(originX, originTop, left, top, right, bottom, radius);
      GL11.glEnd();
    }
    GL11.glPopAttrib();
  }

  /**
   * 用外扩/内缩的圆角轮廓覆盖带绘制实心圆角矩形。
   *
   * <p>实体内部取内缩半个物理像素、半径同步缩小的圆角轮廓；外侧取外扩半个像素、半径同步放大的 轮廓。两条轮廓之间用 {@code GL_TRIANGLE_STRIP} 连接，外沿
   * alpha=0、内沿 alpha=1，从而在 弧线与直边都得到连续覆盖率。这样既能消除硬三角扇的阶梯，又不需要真实 MSAA 帧缓冲，不增加 离屏纹理或渲染遍数；圆角分段沿用 {@link
   * #roundedArcSteps(float)} 的有界共享表。
   *
   * <p>半径不超过半个像素、或矩形尺寸不足以留出正面积内缩面时返回 {@code false}，并且不写出半 个顶点；调用方回退硬填充，保证极小标签的安全区不被负尺寸吞掉。
   */
  private boolean drawAntiAliasedRoundedFill(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float radius,
      float feather,
      int argb,
      float opacity) {
    if (!Float.isFinite(feather)
        || !(feather > 0.01f)
        || !(radius > 0.5f)
        || !(right - left > feather * 2f)
        || !(bottom - top > feather * 2f)) {
      return false;
    }
    float half = feather * 0.5f;
    float outerLeft = left - half;
    float outerTop = top - half;
    float outerRight = right + half;
    float outerBottom = bottom + half;
    float outerRadius = radius + half;
    float innerLeft = left + half;
    float innerTop = top + half;
    float innerRight = right - half;
    float innerBottom = bottom - half;
    float innerRadius = Math.max(0f, radius - half);
    if (innerRadius <= 0.5f) {
      innerRadius = 0f;
    }
    int steps = roundedArcSteps(outerRadius);
    setColor(argb, opacity);
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    GL11.glVertex2f(
        originX + (innerLeft + innerRight) * 0.5f, originTop - (innerTop + innerBottom) * 0.5f);
    emitRoundedContourWithSteps(
        originX, originTop, innerLeft, innerTop, innerRight, innerBottom, innerRadius, steps);
    // 三角扇不会自动闭合；重复首点补齐左上角与中心之间的最后一片三角面。
    GL11.glVertex2f(
        originX + (innerRadius <= 0.5f ? innerLeft : innerLeft + innerRadius),
        originTop - innerTop);
    GL11.glEnd();
    float red = ((argb >>> 16) & 0xff) / 255f;
    float green = ((argb >>> 8) & 0xff) / 255f;
    float blue = (argb & 0xff) / 255f;
    float alpha = clamp(((argb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity));
    GL11.glShadeModel(GL11.GL_SMOOTH);
    GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
    // 上边左端：外轮廓左上弧起点 → 内轮廓对应点。以下沿顺时针走完四条边和四个圆角，
    // 每对顶点分别落在同一角度的外/内轮廓上，strip 自动连接成不漏缝的覆盖带。
    float outerStartX = outerLeft + outerRadius;
    float innerStartX = innerLeft + innerRadius;
    emitFeatherVertex(originX, originTop, outerStartX, outerTop, red, green, blue, 0f);
    emitFeatherVertex(originX, originTop, innerStartX, innerTop, red, green, blue, alpha);
    emitFeatherVertex(originX, originTop, outerRight - outerRadius, outerTop, red, green, blue, 0f);
    emitFeatherVertex(
        originX, originTop, innerRight - innerRadius, innerTop, red, green, blue, alpha);
    emitRoundedFeatherArc(
        originX,
        originTop,
        outerRight - outerRadius,
        outerTop + outerRadius,
        outerRadius,
        innerRight - innerRadius,
        innerTop + innerRadius,
        innerRadius,
        0,
        steps,
        red,
        green,
        blue,
        alpha);
    emitFeatherVertex(
        originX, originTop, outerRight, outerBottom - outerRadius, red, green, blue, 0f);
    emitFeatherVertex(
        originX, originTop, innerRight, innerBottom - innerRadius, red, green, blue, alpha);
    emitRoundedFeatherArc(
        originX,
        originTop,
        outerRight - outerRadius,
        outerBottom - outerRadius,
        outerRadius,
        innerRight - innerRadius,
        innerBottom - innerRadius,
        innerRadius,
        1,
        steps,
        red,
        green,
        blue,
        alpha);
    emitFeatherVertex(
        originX, originTop, outerLeft + outerRadius, outerBottom, red, green, blue, 0f);
    emitFeatherVertex(
        originX, originTop, innerLeft + innerRadius, innerBottom, red, green, blue, alpha);
    emitRoundedFeatherArc(
        originX,
        originTop,
        outerLeft + outerRadius,
        outerBottom - outerRadius,
        outerRadius,
        innerLeft + innerRadius,
        innerBottom - innerRadius,
        innerRadius,
        2,
        steps,
        red,
        green,
        blue,
        alpha);
    emitFeatherVertex(originX, originTop, outerLeft, outerTop + outerRadius, red, green, blue, 0f);
    emitFeatherVertex(
        originX, originTop, innerLeft, innerTop + innerRadius, red, green, blue, alpha);
    emitRoundedFeatherArc(
        originX,
        originTop,
        outerLeft + outerRadius,
        outerTop + outerRadius,
        outerRadius,
        innerLeft + innerRadius,
        innerTop + innerRadius,
        innerRadius,
        3,
        steps,
        red,
        green,
        blue,
        alpha);
    // 闭合 strip 到起始顶点对，消除左上交叠处最后一小段扇形缺口。
    emitFeatherVertex(originX, originTop, outerStartX, outerTop, red, green, blue, 0f);
    emitFeatherVertex(originX, originTop, innerStartX, innerTop, red, green, blue, alpha);
    GL11.glEnd();
    return true;
  }

  /**
   * 沿一个象限发射成对的内外圆角覆盖顶点。
   *
   * <p>内外轮廓共用同一组离散角度，使 {@code GL_TRIANGLE_STRIP} 顶点一一对应，不会因采样数量 不同产生扭曲三角形。内半径为 0
   * 时全部内点收束到内缩矩形的直角顶点，覆盖带自然变成扇面， 正好填满内矩形直角与外圆角之间的角落。
   */
  private static void emitRoundedFeatherArc(
      float originX,
      float originTop,
      float outerCenterX,
      float outerCenterY,
      float outerRadius,
      float innerCenterX,
      float innerCenterY,
      float innerRadius,
      int quadrant,
      int steps,
      float red,
      float green,
      float blue,
      float alpha) {
    ArcUnit unit = ARC_UNITS[steps];
    for (int step = 1; step <= steps; step++) {
      float cosine = unit.cosine[step];
      float sine = unit.sine[step];
      float outerX;
      float outerY;
      float innerX;
      float innerY;
      switch (quadrant) {
        case 0:
          outerX = outerCenterX + sine * outerRadius;
          outerY = outerCenterY - cosine * outerRadius;
          innerX = innerCenterX + sine * innerRadius;
          innerY = innerCenterY - cosine * innerRadius;
          break;
        case 1:
          outerX = outerCenterX + cosine * outerRadius;
          outerY = outerCenterY + sine * outerRadius;
          innerX = innerCenterX + cosine * innerRadius;
          innerY = innerCenterY + sine * innerRadius;
          break;
        case 2:
          outerX = outerCenterX - sine * outerRadius;
          outerY = outerCenterY + cosine * outerRadius;
          innerX = innerCenterX - sine * innerRadius;
          innerY = innerCenterY + cosine * innerRadius;
          break;
        default:
          outerX = outerCenterX - cosine * outerRadius;
          outerY = outerCenterY - sine * outerRadius;
          innerX = innerCenterX - cosine * innerRadius;
          innerY = innerCenterY - sine * innerRadius;
          break;
      }
      emitFeatherVertex(originX, originTop, outerX, outerY, red, green, blue, 0f);
      emitFeatherVertex(originX, originTop, innerX, innerY, red, green, blue, alpha);
    }
  }

  private static int roundedArcSteps(float radius) {
    return Math.max(
        6, Math.min(MAX_ROUNDED_ARC_STEPS, (int) Math.ceil(Math.max(0f, radius) * 1.4f)));
  }

  private static void emitRoundedContour(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float radius) {
    emitRoundedContourWithSteps(
        originX, originTop, left, top, right, bottom, radius, roundedArcSteps(radius));
  }

  /**
   * 用调用方指定的象限采样数提交圆角轮廓。
   *
   * <p>抗锯齿覆盖带的内外轮廓必须共享同一离散角度集合；若内轮廓仍按较小半径重新计算更少的 采样数，三角带配对会错位并在圆角上产生细缝。普通硬填充继续使用上面的自适应重载，本重载
   * 只用于已经确定采样预算的覆盖率路径。
   */
  private static void emitRoundedContourWithSteps(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float radius,
      int steps) {
    emitRoundedContourStart(originX, originTop, left, top, radius);
    if (radius <= 0.5f) {
      GL11.glVertex2f(originX + right, originTop - top);
      GL11.glVertex2f(originX + right, originTop - bottom);
      GL11.glVertex2f(originX + left, originTop - bottom);
      return;
    }
    GL11.glVertex2f(originX + left + radius, originTop - top);
    GL11.glVertex2f(originX + right - radius, originTop - top);
    emitRoundedArcWithSteps(originX, originTop, right - radius, top + radius, radius, 0, steps);
    GL11.glVertex2f(originX + right, originTop - (bottom - radius));
    emitRoundedArcWithSteps(originX, originTop, right - radius, bottom - radius, radius, 1, steps);
    GL11.glVertex2f(originX + left + radius, originTop - bottom);
    emitRoundedArcWithSteps(originX, originTop, left + radius, bottom - radius, radius, 2, steps);
    GL11.glVertex2f(originX + left, originTop - (top + radius));
    emitRoundedArcWithSteps(originX, originTop, left + radius, top + radius, radius, 3, steps);
  }

  /** 提交圆角轮廓的起笔顶点；三角扇填充在末尾复用它闭合，避免留下白色斜向缺口。 */
  private static void emitRoundedContourStart(
      float originX, float originTop, float left, float top, float radius) {
    float startX = radius <= 0.5f ? left : left + radius;
    GL11.glVertex2f(originX + startX, originTop - top);
  }

  /** 按调用方给定采样数提交单个圆角象限；所有角度表均来自固定上界缓存，不在热路径分配。 */
  private static void emitRoundedArcWithSteps(
      float originX,
      float originTop,
      float centerX,
      float centerY,
      float radius,
      int quadrant,
      int steps) {
    ArcUnit unit = ARC_UNITS[steps];
    for (int step = 1; step <= steps; step++) {
      float cosine = unit.cosine[step];
      float sine = unit.sine[step];
      float x;
      float y;
      switch (quadrant) {
        case 0:
          x = centerX + sine * radius;
          y = centerY - cosine * radius;
          break;
        case 1:
          x = centerX + cosine * radius;
          y = centerY + sine * radius;
          break;
        case 2:
          x = centerX - sine * radius;
          y = centerY + cosine * radius;
          break;
        default:
          x = centerX - cosine * radius;
          y = centerY - sine * radius;
          break;
      }
      GL11.glVertex2f(originX + x, originTop - y);
    }
  }

  @Override
  public void drawSprite(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
    tryDrawSprite(resourceKey, bounds, tintArgb, opacity, fitMode, UiBlendMode.NORMAL);
  }

  @Override
  public void drawSprite(
      String resourceKey,
      UiRect bounds,
      int tintArgb,
      float opacity,
      UiTexture.FitMode fitMode,
      UiBlendMode blendMode) {
    tryDrawSprite(resourceKey, bounds, tintArgb, opacity, fitMode, blendMode);
  }

  /**
   * 尝试绘制纹理，并把资源缺失或宿主加载失败返回给调用方。
   *
   * <p>背景壳层需要知道纹理是否真正可用；普通组件仍使用无返回值的 {@link #drawSprite}，避免把资源错误扩散到整页。
   */
  public boolean tryDrawSprite(
      String resourceKey,
      UiRect bounds,
      int tintArgb,
      float opacity,
      UiTexture.FitMode fitMode,
      UiBlendMode blendMode) {
    if (bounds == null || !bounds.isPositive() || resourceKey == null) {
      return false;
    }
    SpriteAPI sprite;
    try {
      sprite = sprite(resourceKey);
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
    if (sprite.getTextureId() <= 0) {
      return false;
    }
    float[] sourceSize = sourceSize(resourceKey, sprite);
    float sourceWidth = sourceSize[0];
    float sourceHeight = sourceSize[1];
    float targetWidth = bounds.width();
    float targetHeight = bounds.height();
    if (fitMode == UiTexture.FitMode.FIT) {
      float scale = Math.min(targetWidth / sourceWidth, targetHeight / sourceHeight);
      targetWidth = Math.max(1f, sourceWidth * scale);
      targetHeight = Math.max(1f, sourceHeight * scale);
    }
    ScreenRect screen = screenRect(bounds);
    float centerX = screen.x + screen.width * 0.5f;
    float centerY = screen.y + screen.height * 0.5f;
    float previousTexX = sprite.getTexX();
    float previousTexY = sprite.getTexY();
    float previousTexWidth = sprite.getTexWidth();
    float previousTexHeight = sprite.getTexHeight();
    GL11.glPushAttrib(SPRITE_STATE_MASK);
    try {
      sprite.setSize(targetWidth * contentScale, targetHeight * contentScale);
      sprite.setCenter(-1f, -1f);
      sprite.setAngle(0f);
      sprite.setTexX(0f);
      sprite.setTexY(0f);
      sprite.setTexWidth(1f);
      sprite.setTexHeight(1f);
      sprite.setColor(color(tintArgb));
      sprite.setAlphaMult(effectiveOpacity(opacity));
      if (blendMode == UiBlendMode.ADDITIVE) {
        sprite.setAdditiveBlend();
      } else {
        sprite.setNormalBlend();
      }
      sprite.renderAtCenter(centerX, centerY);
    } finally {
      restoreTextureWindow(sprite, previousTexX, previousTexY, previousTexWidth, previousTexHeight);
      GL11.glPopAttrib();
    }
    return true;
  }

  @Override
  public boolean drawSpriteIfAvailable(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
    return tryDrawSprite(resourceKey, bounds, tintArgb, opacity, fitMode, UiBlendMode.NORMAL);
  }

  /**
   * 在宿主局部坐标绘制纹理区域。
   *
   * <p>图表代码标识会重复裁切同一字体纹理；该入口不创建 UI 组件，也不改变命中或布局。
   */
  public void drawSpriteRegionAtHost(
      String resourceKey,
      float x,
      float y,
      float width,
      float height,
      float textureX,
      float textureY,
      float textureWidth,
      float textureHeight,
      Color tint,
      float opacity) {
    if (!Float.isFinite(x)
        || !Float.isFinite(y)
        || !Float.isFinite(width)
        || !Float.isFinite(height)
        || width <= 0f
        || height <= 0f) {
      return;
    }
    SpriteAPI sprite;
    try {
      sprite = sprite(resourceKey);
    } catch (RuntimeException | LinkageError failure) {
      return;
    }
    ScreenRect screen = screenRect(x, y, width, height);
    float previousTexX = sprite.getTexX();
    float previousTexY = sprite.getTexY();
    float previousTexWidth = sprite.getTexWidth();
    float previousTexHeight = sprite.getTexHeight();
    GL11.glPushAttrib(SPRITE_STATE_MASK);
    try {
      sprite.setSize(screen.width, screen.height);
      sprite.setCenter(-1f, -1f);
      sprite.setAngle(0f);
      // renderRegion 的参数会与 Sprite 自身的 tex window 相乘；字体图集直接设置归一化窗口，
      // 避免旧窗口或倍率把单个字形裁成零面积。
      sprite.setTexX(clamp(textureX));
      sprite.setTexY(clamp(textureY));
      sprite.setTexWidth(clamp(textureWidth));
      sprite.setTexHeight(clamp(textureHeight));
      sprite.setColor(tint == null ? Color.WHITE : tint);
      sprite.setAlphaMult(effectiveOpacity(opacity));
      sprite.setNormalBlend();
      sprite.renderAtCenter(screen.x + screen.width * 0.5f, screen.y + screen.height * 0.5f);
    } finally {
      restoreTextureWindow(sprite, previousTexX, previousTexY, previousTexWidth, previousTexHeight);
      GL11.glPopAttrib();
    }
  }

  /**
   * 一次绑定纹理并批量提交同一图集内的多个局部矩形，避免每个字形都进入 Sprite 状态机。
   *
   * <p>每个区域占 8 个 float：局部 x/y/宽/高与归一化纹理 u/v/宽/高。调用方只传同一张图集的区域；空白或非法区域会被跳过，不改变裁剪或透明度栈。
   *
   * <p>保留五参数入口给不依赖逻辑字号的通用贴图批绘；它等价于纹理缩放 1.0，字体字形必须走 下方带 {@code textureScale} 的重载，否则小数逻辑字号会丢失真实采样倍率。
   */
  public void drawSpriteRegionsAtHost(
      String resourceKey, float[] regions, int regionCount, int tintArgb, float opacity) {
    drawSpriteRegionsAtHost(resourceKey, regions, regionCount, tintArgb, opacity, 1f);
  }

  /**
   * 批量提交同一图集字形区域，并把字体自身逻辑缩放纳入纹理过滤判断。
   *
   * <p>逻辑字号如 default12 会加载 15px 原生 BMFont 再以 14/15 等比缩放。防复发：过滤倍率 不能只取工作台 {@code
   * contentScale}；当工作台缩放为 1.0 时，即使字形实际缩放为 0.933， 仍按最近邻采样会丢掉细笔画或产生锯齿，随后人工叠柔光又会发糊。这里以 {@code
   * contentScale * textureScale} 作为真实像素缩放，非整数时线性过滤，整数倍才保留像素边缘。
   */
  public void drawSpriteRegionsAtHost(
      String resourceKey,
      float[] regions,
      int regionCount,
      int tintArgb,
      float opacity,
      float textureScale) {
    if (resourceKey == null
        || regions == null
        || regionCount <= 0
        || (long) regionCount * 8L > regions.length) {
      return;
    }
    SpriteAPI sprite;
    try {
      sprite = sprite(resourceKey);
    } catch (RuntimeException | LinkageError failure) {
      return;
    }
    if (sprite.getTextureId() <= 0) {
      return;
    }
    float alpha = clamp(((tintArgb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity));
    // BMFont 图集采用预乘 Alpha（透明边缘的 RGB 与 A 同步衰减）。
    // 先乘透明度，再用 ONE / ONE_MINUS_SRC_ALPHA，避免混合时把笔画边缘重复压暗成脏描边。
    float red = ((tintArgb >>> 16) & 0xff) / 255f * alpha;
    float green = ((tintArgb >>> 8) & 0xff) / 255f * alpha;
    float blue = (tintArgb & 0xff) / 255f * alpha;
    float originX = position.getX();
    float originTop = position.getY() + position.getHeight();
    GL11.glPushAttrib(SPRITE_STATE_MASK);
    try {
      // 字体图集按 ILP 四边形批绘；若宿主或其它 Mod 留下了多边形平滑、剔除或深度测试状态，
      // 四边形内部的两枚三角形会沿对角线出现缺片或亮边，因此每个 UI 纹理批都先显式关闭这些状态。
      disable2dRasterObstructions();
      sprite.bindTexture();
      GL11.glEnable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
      // ABI 或旧调用方可能传入 NaN/非正倍率；这类值不能悄悄改变过滤模式，回退到 1.0
      // 保持与兼容入口相同的行为，再由工作台 contentScale 单独决定是否整数倍。
      float safeTextureScale =
          Float.isFinite(textureScale) && textureScale > 0f ? textureScale : 1f;
      // 真正采样倍率是“工作台像素缩放 × 字体逻辑缩放”。过去只传 contentScale，导致
      // default12 在 14/15 缩放下仍被判成整数倍最近邻，细笔画因此断裂或发糊。
      int fontFilter = fontTextureFilter(contentScale * safeTextureScale);
      GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, fontFilter);
      GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, fontFilter);
      GL11.glColor4f(red, green, blue, alpha);
      GL11.glBegin(GL11.GL_QUADS);
      for (int index = 0; index < regionCount; index++) {
        int offset = index * 8;
        float width = regions[offset + 2];
        float height = regions[offset + 3];
        float textureX = clamp(regions[offset + 4]);
        float textureY = clamp(regions[offset + 5]);
        float textureWidth = clamp(regions[offset + 6]);
        float textureHeight = clamp(regions[offset + 7]);
        if (!Float.isFinite(width)
            || !Float.isFinite(height)
            || width <= 0f
            || height <= 0f
            || textureWidth <= 0f
            || textureHeight <= 0f) {
          continue;
        }
        float scaledX = regions[offset] * contentScale;
        float scaledY = regions[offset + 1] * contentScale;
        float scaledWidth = width * contentScale;
        float scaledHeight = height * contentScale;
        // 每个字形使用连续坐标，避免缩放后逐字取整造成字宽抖动、笔画丢失和裁切。
        float left = originX + scaledX;
        float bottom = originTop - scaledY - scaledHeight;
        float right = left + scaledWidth;
        float top = bottom + scaledHeight;
        GL11.glTexCoord2f(textureX, textureY);
        GL11.glVertex2f(left, bottom);
        GL11.glTexCoord2f(textureX, textureY + textureHeight);
        GL11.glVertex2f(left, top);
        GL11.glTexCoord2f(textureX + textureWidth, textureY + textureHeight);
        GL11.glVertex2f(right, top);
        GL11.glTexCoord2f(textureX + textureWidth, textureY);
        GL11.glVertex2f(right, bottom);
      }
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  /** 位图字体在整数倍缩放下使用最近邻保持像素边缘；非整数缩放使用线性过滤， 避免 0.92 等常见工作台比例下按最近邻抽样丢掉细笔画。 */
  static int fontTextureFilter(float scale) {
    float rounded = Math.round(scale);
    return Math.abs(scale - rounded) < 0.01f ? GL11.GL_NEAREST : GL11.GL_LINEAR;
  }

  @Override
  public void drawNinePatch(
      String resourceKey, UiRect bounds, UiInsets slices, int tintArgb, float opacity) {
    drawNinePatch(resourceKey, bounds, slices, tintArgb, opacity, UiBlendMode.NORMAL);
  }

  @Override
  public void drawNinePatch(
      String resourceKey,
      UiRect bounds,
      UiInsets slices,
      int tintArgb,
      float opacity,
      UiBlendMode blendMode) {
    if (slices == null || slices.isZero()) {
      drawSprite(resourceKey, bounds, tintArgb, opacity, UiTexture.FitMode.STRETCH, blendMode);
      return;
    }
    SpriteAPI sprite;
    try {
      sprite = sprite(resourceKey);
    } catch (RuntimeException | LinkageError failure) {
      return;
    }
    float[] sourceSize = sourceSize(resourceKey, sprite);
    float sourceWidth = sourceSize[0];
    float sourceHeight = sourceSize[1];
    float[] columns = patchColumns(bounds, slices);
    float[] rows = patchRows(bounds, slices);
    for (int column = 0; column < 3; column++) {
      for (int row = 0; row < 3; row++) {
        drawPatch(
            sprite,
            bounds,
            slices,
            sourceWidth,
            sourceHeight,
            columns,
            rows,
            column,
            row,
            tintArgb,
            opacity,
            blendMode);
      }
    }
  }

  @Override
  public void pushClip(UiRect clip) {
    UiRect requested = clip == null ? UiRect.EMPTY : clip;
    boolean outermost = clips.isEmpty();
    UiRect effective = outermost ? requested : clips.peekLast().intersection(requested);
    // 只有最外层保存 GL scissor 状态；内层仅重设交集，弹出时按 Java 栈恢复父级裁剪。
    if (outermost) {
      GL11.glPushAttrib(GL11.GL_SCISSOR_BIT);
    }
    clips.addLast(effective);
    applyClip(effective);
  }

  @Override
  public void popClip() {
    if (clips.isEmpty()) {
      return;
    }
    clips.removeLast();
    if (clips.isEmpty()) {
      GL11.glPopAttrib();
      scissorCacheValid = false;
    } else {
      applyClip(clips.peekLast());
    }
  }

  @Override
  public boolean intersectsClip(UiRect bounds) {
    if (bounds == null || !bounds.isPositive()) {
      return false;
    }
    UiRect current = clips.peekLast();
    return current == null || current.intersects(bounds);
  }

  @Override
  public UiRect currentClipBounds() {
    // clips 栈顶已经保存外层裁剪与每次 push 的交集；直接返回不可变快照，不在热绘制路径创建新矩形。
    return clips.peekLast();
  }

  @Override
  public void pushOpacity(float opacity) {
    if (Float.isNaN(opacity) || Float.isInfinite(opacity) || opacity < 0f || opacity > 1f) {
      throw new IllegalArgumentException("opacity must be in [0, 1]");
    }
    if (opacityDepth == opacityStack.length) {
      opacityStack = Arrays.copyOf(opacityStack, opacityStack.length * 2);
    }
    opacityStack[opacityDepth++] = opacity;
  }

  @Override
  public void popOpacity() {
    if (opacityDepth > 0) {
      opacityDepth--;
    }
  }

  private SpriteAPI sprite(String resourceKey) {
    SpriteAPI cached = SPRITES.get(resourceKey);
    if (cached != null) {
      return cached;
    }
    SpriteAPI loaded = Global.getSettings().getSprite(resourceKey);
    if (loaded == null) {
      throw new IllegalArgumentException("sprite not found: " + resourceKey);
    }
    SPRITES.put(resourceKey, loaded);
    SPRITE_SIZES.put(
        resourceKey,
        new float[] {Math.max(1f, loaded.getWidth()), Math.max(1f, loaded.getHeight())});
    return loaded;
  }

  private float[] sourceSize(String resourceKey, SpriteAPI sprite) {
    float[] cached = SPRITE_SIZES.get(resourceKey);
    if (cached != null) {
      return cached;
    }
    float[] size = new float[] {Math.max(1f, sprite.getWidth()), Math.max(1f, sprite.getHeight())};
    SPRITE_SIZES.put(resourceKey, size);
    return size;
  }

  private ScreenRect screenRect(UiRect local) {
    return screenRect(local.x(), local.y(), local.width(), local.height());
  }

  private ScreenRect screenRect(float x, float y, float width, float height) {
    return new ScreenRect(
        position.getX() + x * contentScale,
        position.getY() + position.getHeight() - (y + height) * contentScale,
        width * contentScale,
        height * contentScale);
  }

  private void applyClip(UiRect clip) {
    try {
      if (clip == null || !clip.isPositive()) {
        applyScissor(0, 0, 0, 0);
        return;
      }
      if (!ensureScreenScaleLoaded()) {
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        scissorCacheValid = false;
        return;
      }
      ScreenRect screen = screenRect(clip);
      float scale = Math.max(0.01f, screenScaleMult);
      int screenHeight = Display.getHeight();
      int x = Math.round(screen.x * scale);
      int y = Math.round(screen.y * scale);
      int width = Math.max(0, Math.round(screen.width * scale));
      int height = Math.max(0, Math.round(screen.height * scale));
      if (x < 0) {
        width += x;
        x = 0;
      }
      if (y < 0) {
        height += y;
        y = 0;
      }
      width = Math.min(width, Math.max(0, Display.getWidth() - x));
      height = Math.min(height, Math.max(0, screenHeight - y));
      applyScissor(x, y, width, height);
    } catch (RuntimeException | LinkageError failure) {
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
      scissorCacheValid = false;
    }
  }

  private void applyScissor(int x, int y, int width, int height) {
    if (scissorCacheValid
        && scissorX == x
        && scissorY == y
        && scissorWidth == width
        && scissorHeight == height) {
      return;
    }
    GL11.glEnable(GL11.GL_SCISSOR_TEST);
    GL11.glScissor(x, y, width, height);
    scissorX = x;
    scissorY = y;
    scissorWidth = width;
    scissorHeight = height;
    scissorCacheValid = true;
  }

  private void setColor(int argb, float opacity) {
    GL11.glColor4f(
        ((argb >>> 16) & 0xff) / 255f,
        ((argb >>> 8) & 0xff) / 255f,
        (argb & 0xff) / 255f,
        clamp(((argb >>> 24) & 0xff) / 255f * effectiveOpacity(opacity)));
  }

  private void drawPatch(
      SpriteAPI sprite,
      UiRect bounds,
      UiInsets slices,
      float sourceWidth,
      float sourceHeight,
      float[] columns,
      float[] rows,
      int column,
      int row,
      int tintArgb,
      float opacity,
      UiBlendMode blendMode) {
    float targetX = columns[column];
    float targetY = rows[row];
    float targetWidth = columns[column + 1] - targetX;
    float targetHeight = rows[row + 1] - targetY;
    if (targetWidth <= 0f || targetHeight <= 0f) {
      return;
    }
    float texLeft = sourceSlice(slices.left(), sourceWidth, column == 0);
    float texRight = 1f - sourceSlice(slices.right(), sourceWidth, column == 2);
    float texBottom = sourceSlice(slices.bottom(), sourceHeight, row == 0);
    float texTop = 1f - sourceSlice(slices.top(), sourceHeight, row == 2);
    ScreenRect screen =
        screenRect(bounds.x() + targetX, bounds.y() + targetY, targetWidth, targetHeight);
    float previousTexX = sprite.getTexX();
    float previousTexY = sprite.getTexY();
    float previousTexWidth = sprite.getTexWidth();
    float previousTexHeight = sprite.getTexHeight();
    GL11.glPushAttrib(SPRITE_STATE_MASK);
    try {
      sprite.setSize(screen.width, screen.height);
      sprite.setCenter(-1f, -1f);
      sprite.setAngle(0f);
      sprite.setTexX(0f);
      sprite.setTexY(0f);
      sprite.setTexWidth(1f);
      sprite.setTexHeight(1f);
      sprite.setColor(color(tintArgb));
      sprite.setAlphaMult(effectiveOpacity(opacity));
      if (blendMode == UiBlendMode.ADDITIVE) {
        sprite.setAdditiveBlend();
      } else {
        sprite.setNormalBlend();
      }
      sprite.renderRegionAtCenter(
          screen.x + screen.width * 0.5f,
          screen.y + screen.height * 0.5f,
          texLeft,
          texBottom,
          texRight - texLeft,
          texTop - texBottom);
    } finally {
      restoreTextureWindow(sprite, previousTexX, previousTexY, previousTexWidth, previousTexHeight);
      GL11.glPopAttrib();
    }
  }

  private static void restoreTextureWindow(
      SpriteAPI sprite, float texX, float texY, float texWidth, float texHeight) {
    sprite.setTexX(texX);
    sprite.setTexY(texY);
    sprite.setTexWidth(texWidth);
    sprite.setTexHeight(texHeight);
  }

  private static float sourceSlice(float value, float sourceSize, boolean edge) {
    return edge ? Math.max(0f, Math.min(1f, value / Math.max(1f, sourceSize))) : 0f;
  }

  private static float[] patchColumns(UiRect bounds, UiInsets slices) {
    float left = Math.min(slices.left(), bounds.width() * 0.5f);
    float right = Math.min(slices.right(), bounds.width() * 0.5f);
    return new float[] {0f, left, Math.max(left, bounds.width() - right), bounds.width()};
  }

  private static float[] patchRows(UiRect bounds, UiInsets slices) {
    float top = Math.min(slices.top(), bounds.height() * 0.5f);
    float bottom = Math.min(slices.bottom(), bounds.height() * 0.5f);
    return new float[] {0f, bottom, Math.max(bottom, bounds.height() - top), bounds.height()};
  }

  private static Color color(int argb) {
    return new Color(argb, true);
  }

  private static float clamp(float value) {
    return Math.max(0f, Math.min(1f, value));
  }

  /**
   * 关闭会破坏二维 UI 三角扇/四边形的宿主 OpenGL 状态。
   *
   * <p>壳体 GL 路径已经显式关闭剔除、深度、模板、Alpha 测试和多边形平滑；retained 路径同样必须 自洽，不能假设上一帧或其它 Mod
   * 会替我们清理状态。尤其是多边形平滑会把三角扇内部的径向边 当成轮廓边处理，在 Intel 驱动上表现为跨卡片、按钮和行背景的白色刀片状缺片。调用方必须用 {@code
   * GL_ENABLE_BIT} 的 push/pop 包住本方法，保证绘制后完整恢复宿主状态。
   */
  private static void disable2dRasterObstructions() {
    GL11.glDisable(GL11.GL_CULL_FACE);
    GL11.glDisable(GL11.GL_DEPTH_TEST);
    GL11.glDisable(GL11.GL_STENCIL_TEST);
    GL11.glDisable(GL11.GL_ALPHA_TEST);
    GL11.glDisable(GL11.GL_POLYGON_SMOOTH);
  }

  private float scaledLineWidth(float logicalWidth) {
    float scale = ensureScreenScaleLoaded() ? Math.max(1f, screenScaleMult) : 1f;
    return Math.max(1f, logicalWidth * contentScale * scale);
  }

  /**
   * 返回一个物理像素覆盖率带在 GL 坐标中的宽度。
   *
   * <p>几何坐标已经乘以 {@code contentScale}，而 framebuffer 还要再乘宿主 {@code screenScaleMult}； 因此一个真正的屏幕像素在 GL
   * 坐标中不是固定 1，而是 {@code 1 / screenScaleMult}。之前把抗锯齿 线宽直接乘以逻辑缩放会让高 DPI 或小窗口下的羽化带跨越多物理像素，既发糊又仍保留硬台阶；
   * 这里只按 framebuffer 倍率换算，并夹紧到 0.5–4 倍的可信配置区间，避免异常宿主值放大成整块 透明边或缩成零宽。缩放读取失败时沿用上下文缓存的 fail-closed 值
   * 1，不抛异常中断整帧。
   */
  private float antiAliasFeatherWidth() {
    float scale = ensureScreenScaleLoaded() ? screenScaleMult : 1f;
    return StarsectorChamferCoverageV1.featherWidthForScale(scale);
  }

  /**
   * 返回实心切角填充外沿的平滑过渡线宽。
   *
   * <p>三角扇本身没有亚像素覆盖；只叠 1px 同色线时，1366 缩放下倒角仍呈明显的 1px 阶梯。 这里把同色平滑线略微加宽而不增加额外 draw
   * call，让外侧像素获得更连续的部分覆盖； 内外层一起按同一量外移，暗槽带在倒角上的可见宽度保持不变。
   */
  private float smoothFillContourWidth() {
    return Math.max(1.5f, scaledLineWidth(1.5f));
  }

  private boolean ensureScreenScaleLoaded() {
    if (screenScaleRead) {
      return screenScaleAvailable;
    }
    screenScaleRead = true;
    try {
      screenScaleMult = Global.getSettings().getScreenScaleMult();
      screenScaleAvailable = true;
    } catch (RuntimeException | LinkageError ignored) {
      // 查询失败后保持上下文内 fail closed，避免每节点重复访问宿主设置。
      screenScaleAvailable = false;
    }
    return screenScaleAvailable;
  }

  private float effectiveOpacity(float opacity) {
    float result = alphaMult * clamp(opacity);
    for (int index = 0; index < opacityDepth; index++) {
      result *= opacityStack[index];
    }
    return clamp(result);
  }

  private static final class ScreenRect {
    private final float x;
    private final float y;
    private final float width;
    private final float height;

    private ScreenRect(float x, float y, float width, float height) {
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
    }

    private boolean isPositive() {
      return width > 0f && height > 0f;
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
}
