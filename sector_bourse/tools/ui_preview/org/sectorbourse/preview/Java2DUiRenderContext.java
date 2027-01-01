/*
 * 职责：把共享 retained 组件树的填充、边框、纹理、文本和裁剪命令绘制到 Java2D。
 * 输入/输出：Graphics2D 与逻辑 UiRect 输出离屏像素；不创建第二套页面布局。
 * 边界：仅供 LAYOUT SCHEMATIC 预览，不证明游戏 GL 字体、纹理绑定、DPI 或输入。
 * 失败语义：纹理缺失返回 false；绘制异常由调用方保留，不用于伪造视觉通过。
 * 最近修改：2026-12-16。
 */
package org.sectorbourse.preview;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.imageio.ImageIO;
import org.sectorbourse.adapters.starsector.ui.framework.UiLogicalFontV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRenderContext;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTexture;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;

/** 共享 retained tree 的 Java2D 示意后端。 */
final class Java2DUiRenderContext implements UiRenderContext {
  private static final Map<String, BufferedImage> IMAGES = new HashMap<String, BufferedImage>();

  private final Graphics2D graphics;
  private final UiTheme theme;
  private final long animationTimeNanos;
  private final ArrayList<Shape> clips = new ArrayList<Shape>();
  private final List<UiRect> logicalClipStack = new ArrayList<UiRect>();
  private final List<Boolean> clipTopScrollStack = new ArrayList<Boolean>();
  private final List<Boolean> clipBottomScrollStack = new ArrayList<Boolean>();
  private UiRect logicalClip;
  private boolean logicalClipTopIsScroll;
  private boolean logicalClipBottomIsScroll;
  private final Deque<Float> opacities = new ArrayDeque<Float>();
  private final Map<String, Font> fonts = new HashMap<String, Font>();
  private final List<TextDrawV1> textDraws = new ArrayList<TextDrawV1>();

  /** 按绘制顺序记录的不透明面，供结构证据剔除被浮层真实遮住的底层文字。 */
  private final List<OpaqueSurfaceDrawV1> opaqueSurfaceDraws = new ArrayList<OpaqueSurfaceDrawV1>();

  private int paintSequence;

  Java2DUiRenderContext(Graphics2D graphics) {
    this(graphics, System.nanoTime());
  }

  Java2DUiRenderContext(Graphics2D graphics, long animationTimeNanos) {
    this.graphics = Objects.requireNonNull(graphics, "graphics");
    // 预览直接复用当前活动主题；正文、表格和微字号不得在这里偷偷加 px，否则断行、列宽和
    // 文本边界证据会基于另一套排版，无法代表游戏中的 UiTheme.defaults()。
    theme = UiTheme.defaults();
    this.animationTimeNanos = animationTimeNanos;
  }

  @Override
  public UiTheme theme() {
    return theme;
  }

  @Override
  public long animationTimeNanos() {
    return animationTimeNanos;
  }

  /** 清空本表面累计的真实 drawText 记录，供结构与文本一致性证据复用。 */
  void clearTextDraws() {
    textDraws.clear();
    opaqueSurfaceDraws.clear();
    paintSequence = 0;
  }

  List<TextDrawV1> textDraws() {
    return java.util.Collections.unmodifiableList(new ArrayList<TextDrawV1>(textDraws));
  }

  List<OpaqueSurfaceDrawV1> opaqueSurfaceDraws() {
    return java.util.Collections.unmodifiableList(
        new ArrayList<OpaqueSurfaceDrawV1>(opaqueSurfaceDraws));
  }

  @Override
  public String displayText(String text) {
    return PreviewCopyV1.t(text == null ? "" : text);
  }

  @Override
  public float textWidth(String text, String fontKey) {
    Font font = font(fontKey);
    return graphics.getFontMetrics(font).stringWidth(PreviewCopyV1.t(text == null ? "" : text));
  }

  @Override
  public int lineHeight(String fontKey) {
    // AWT 的 FontMetrics.getHeight 包含较大的平台行距，和实机 BMFont 的可见字形带不一致；
    // 预览布局必须复用共享逻辑视觉行高，否则预览会比实机更松散或体积膨胀。
    return UiLogicalFontV1.visualLineHeight(fontKey);
  }

  @Override
  public void fill(UiRect bounds, int argb, float opacity) {
    if (!bounds.isPositive()) {
      return;
    }
    recordOpaqueSurface(bounds, argb, opacity);
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.fillRect(
        Math.round(bounds.x()),
        Math.round(bounds.y()),
        Math.max(1, Math.round(bounds.width())),
        Math.max(1, Math.round(bounds.height())));
    graphics.setComposite(previous);
  }

  @Override
  public void fillBatch(List<UiRect> bounds, int argb, float opacity) {
    if (bounds == null || bounds.isEmpty()) {
      return;
    }
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    for (UiRect rect : bounds) {
      if (rect == null || !rect.isPositive()) {
        continue;
      }
      recordOpaqueSurface(rect, argb, opacity);
      graphics.fillRect(
          Math.round(rect.x()),
          Math.round(rect.y()),
          Math.max(1, Math.round(rect.width())),
          Math.max(1, Math.round(rect.height())));
    }
    graphics.setComposite(previous);
  }

  @Override
  public void fillRounded(UiRect bounds, float radius, int argb, float opacity) {
    if (bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    recordOpaqueSurface(bounds, argb, opacity);
    float clampedRadius =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.fill(
        new RoundRectangle2D.Float(
            bounds.x(),
            bounds.y(),
            bounds.width(),
            bounds.height(),
            clampedRadius * 2f,
            clampedRadius * 2f));
    graphics.setComposite(previous);
  }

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
        || holeBounds.bottom() > outerBounds.bottom()) {
      fillRounded(outerBounds, outerRadius, argb, opacity);
      return;
    }
    float safeOuterRadius =
        Math.max(
            0f, Math.min(outerRadius, Math.min(outerBounds.width(), outerBounds.height()) * 0.5f));
    float safeHoleRadius =
        Math.max(
            0f, Math.min(holeRadius, Math.min(holeBounds.width(), holeBounds.height()) * 0.5f));
    Path2D.Float path = new Path2D.Float(Path2D.WIND_EVEN_ODD);
    path.append(
        new RoundRectangle2D.Float(
            outerBounds.x(),
            outerBounds.y(),
            outerBounds.width(),
            outerBounds.height(),
            safeOuterRadius * 2f,
            safeOuterRadius * 2f),
        false);
    path.append(
        new RoundRectangle2D.Float(
            holeBounds.x(),
            holeBounds.y(),
            holeBounds.width(),
            holeBounds.height(),
            safeHoleRadius * 2f,
            safeHoleRadius * 2f),
        false);
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.fill(path);
    graphics.setComposite(previous);
  }

  /**
   * 用偶奇填充规则绘制切角外轮廓与圆角舷窗之间的环带。
   *
   * <p>Java2D 预览与实机 OpenGL 共用同一几何语义：外轮廓按四角切角构造，内孔保留舷窗圆角；任一 边界无效时退化到完整切角面，不能留下未扣孔的实心块冒充透明窗口。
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
    if (!validHole(outerBounds, holeBounds) || !(opacity > 0f)) {
      fillChamfered(
          outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, opacity);
      return;
    }
    float safeHoleRadius =
        Math.max(
            0f, Math.min(holeRadius, Math.min(holeBounds.width(), holeBounds.height()) * 0.5f));
    Path2D.Float path =
        chamferPath(outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut);
    path.setWindingRule(Path2D.WIND_EVEN_ODD);
    path.append(
        new RoundRectangle2D.Float(
            holeBounds.x(),
            holeBounds.y(),
            holeBounds.width(),
            holeBounds.height(),
            safeHoleRadius * 2f,
            safeHoleRadius * 2f),
        false);
    fillEvenOdd(path, argb, opacity);
  }

  /**
   * 绘制切角背板并扣除至多两个矩形舷窗安全带。
   *
   * <p>矩形孔代表金属框外侧需要完整透出底层场景的安全区；越界或退化的孔会被忽略，其余有效孔仍按 偶奇规则扣除，避免单个异常开口破坏整张订单页背板。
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
    if ((!firstValid && !secondValid) || !(opacity > 0f)) {
      fillChamfered(
          outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, opacity);
      return;
    }
    Path2D.Float path =
        chamferPath(outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut);
    path.setWindingRule(Path2D.WIND_EVEN_ODD);
    if (firstValid) {
      path.append(
          new java.awt.geom.Rectangle2D.Float(
              firstHole.x(), firstHole.y(), firstHole.width(), firstHole.height()),
          false);
    }
    if (secondValid) {
      path.append(
          new java.awt.geom.Rectangle2D.Float(
              secondHole.x(), secondHole.y(), secondHole.width(), secondHole.height()),
          false);
    }
    fillEvenOdd(path, argb, opacity);
  }

  private void fillEvenOdd(Path2D.Float path, int argb, float opacity) {
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.fill(path);
    graphics.setComposite(previous);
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

  @Override
  public void fillChamfered(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity) {
    if (bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    recordOpaqueSurface(bounds, argb, opacity);
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.fill(chamferPath(bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut));
    graphics.setComposite(previous);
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
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    java.awt.geom.Path2D.Float ring = new java.awt.geom.Path2D.Float();
    double sweep = Math.max(-360d, Math.min(360d, sweepDegrees));
    if (Math.abs(sweep) >= 359.999d) {
      ring.setWindingRule(java.awt.geom.Path2D.WIND_EVEN_ODD);
      ring.append(
          new java.awt.geom.Ellipse2D.Float(
              centerX - outerRadius, centerY - outerRadius, outerRadius * 2f, outerRadius * 2f),
          false);
      if (innerRadius > 0f) {
        ring.append(
            new java.awt.geom.Ellipse2D.Float(
                centerX - innerRadius, centerY - innerRadius, innerRadius * 2f, innerRadius * 2f),
            false);
      }
    } else {
      // Java2D 的角度从 3 点钟逆时针计；这里转换成 12 点钟顺时针的目标契约。
      double javaStart = 90d - startDegrees;
      double javaExtent = -sweep;
      java.awt.geom.Arc2D.Float outer =
          new java.awt.geom.Arc2D.Float(
              centerX - outerRadius,
              centerY - outerRadius,
              outerRadius * 2f,
              outerRadius * 2f,
              (float) javaStart,
              (float) javaExtent,
              java.awt.geom.Arc2D.OPEN);
      ring.append(outer, true);
      if (innerRadius > 0f) {
        java.awt.geom.Arc2D.Float inner =
            new java.awt.geom.Arc2D.Float(
                centerX - innerRadius,
                centerY - innerRadius,
                innerRadius * 2f,
                innerRadius * 2f,
                (float) (javaStart + javaExtent),
                (float) (-javaExtent),
                java.awt.geom.Arc2D.OPEN);
        ring.append(inner, true);
      } else {
        ring.lineTo(centerX, centerY);
      }
      ring.closePath();
    }
    graphics.fill(ring);
    graphics.setComposite(previous);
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
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.setStroke(new BasicStroke(Math.max(1f, width)));
    graphics.draw(new Line2D.Float(x1, y1, x2, y2));
    graphics.setComposite(previous);
  }

  @Override
  public void drawLines(List<LineSegment> lines, int argb, float width, float opacity) {
    if (lines == null || lines.isEmpty() || !Float.isFinite(width) || width <= 0f) {
      return;
    }
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.setStroke(new BasicStroke(Math.max(1f, width)));
    for (LineSegment line : lines) {
      if (line != null) {
        graphics.draw(new Line2D.Float(line.x1(), line.y1(), line.x2(), line.y2()));
      }
    }
    graphics.setComposite(previous);
  }

  @Override
  public void stroke(UiRect bounds, int argb, float borderWidth, float opacity) {
    if (!bounds.isPositive() || borderWidth <= 0f) {
      return;
    }
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.setStroke(new BasicStroke(Math.max(1f, borderWidth)));
    graphics.drawRect(
        Math.round(bounds.x()),
        Math.round(bounds.y()),
        Math.max(1, Math.round(bounds.width()) - 1),
        Math.max(1, Math.round(bounds.height()) - 1));
    graphics.setComposite(previous);
  }

  @Override
  public void strokeRounded(
      UiRect bounds, float radius, int argb, float borderWidth, float opacity) {
    if (bounds == null || !bounds.isPositive() || !(borderWidth > 0f) || !(opacity > 0f)) {
      return;
    }
    float clampedRadius =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.setStroke(new BasicStroke(Math.max(1f, borderWidth)));
    graphics.draw(
        new RoundRectangle2D.Float(
            bounds.x(),
            bounds.y(),
            Math.max(1f, bounds.width() - 1f),
            Math.max(1f, bounds.height() - 1f),
            clampedRadius * 2f,
            clampedRadius * 2f));
    graphics.setComposite(previous);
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
    if (bounds == null || !bounds.isPositive() || !(borderWidth > 0f) || !(opacity > 0f)) {
      return;
    }
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setColor(color(argb));
    graphics.setStroke(new BasicStroke(Math.max(1f, borderWidth)));
    graphics.draw(chamferPath(bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut));
    graphics.setComposite(previous);
  }

  private static Path2D.Float chamferPath(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut) {
    float limit = Math.min(bounds.width(), bounds.height()) * 0.48f;
    float tl = Math.max(0f, Math.min(topLeftCut, limit));
    float tr = Math.max(0f, Math.min(topRightCut, limit));
    float br = Math.max(0f, Math.min(bottomRightCut, limit));
    float bl = Math.max(0f, Math.min(bottomLeftCut, limit));
    float left = bounds.x();
    float top = bounds.y();
    float right = bounds.right();
    float bottom = bounds.bottom();
    Path2D.Float path = new Path2D.Float();
    path.moveTo(left + tl, top);
    path.lineTo(right - tr, top);
    path.lineTo(right, top + tr);
    path.lineTo(right, bottom - br);
    path.lineTo(right - br, bottom);
    path.lineTo(left + bl, bottom);
    path.lineTo(left, bottom - bl);
    path.lineTo(left, top + tl);
    path.closePath();
    return path;
  }

  @Override
  public void drawText(
      String text,
      UiRect bounds,
      String fontKey,
      int argb,
      float opacity,
      UiTextAlignment alignment) {
    if (!bounds.isPositive() || text == null || text.isEmpty()) {
      return;
    }
    String source = PreviewCopyV1.t(text);
    PreviewCopyV1.reportEllipsis(source);
    Font font = font(fontKey);
    FontMetrics metrics = graphics.getFontMetrics(font);
    FontRenderContext fontContext = graphics.getFontRenderContext();
    GlyphVector glyphVector = font.createGlyphVector(fontContext, source);
    Rectangle2D visualBounds = glyphVector.getVisualBounds();
    int width = metrics.stringWidth(source);
    if (width > bounds.width() + 0.5f) {
      PreviewCopyV1.reportTruncation(source, bounds.width(), width);
    }
    int x = Math.round(bounds.x());
    if (alignment == UiTextAlignment.CENTER) {
      x += Math.max(0, Math.round((bounds.width() - width) * 0.5f));
    } else if (alignment == UiTextAlignment.RIGHT) {
      x += Math.max(0, Math.round(bounds.width() - width));
    }
    // 垂直居中必须按 GlyphVector 的真实可视字形带计算；FontMetrics.getHeight() 包含平台行距，
    // 用它对齐会把接近逻辑行高的文本整体下推并在节点自身 clip 处削掉几个像素。实机 FNT 按真实字形行高居中，
    // 预览也必须采用同一视觉盒语义，才能让证据失败对应真实裁切而不是 Java2D 平台度量差异。
    float visualHeight = (float) visualBounds.getHeight();
    float desiredVisualTop = bounds.y() + (bounds.height() - visualHeight) * 0.5f;
    float baseline = desiredVisualTop - (float) visualBounds.getMinY();
    float visualTop = baseline + (float) visualBounds.getMinY();
    float visualBottom = baseline + (float) visualBounds.getMaxY();
    UiRect clip = logicalClip;
    boolean hasClip = clip != null && clip.isPositive();
    float clipTop = hasClip ? clip.y() : 0f;
    float clipBottom = hasClip ? clip.bottom() : 0f;
    int sequence = nextPaintSequence();
    textDraws.add(
        new TextDrawV1(
            source,
            bounds,
            fontKey,
            width,
            metrics.getHeight(),
            alignment,
            visualTop,
            visualBottom,
            hasClip,
            clipTop,
            clipBottom,
            clip,
            logicalClipTopIsScroll,
            logicalClipBottomIsScroll,
            sequence));
    Composite previous = graphics.getComposite();
    graphics.setComposite(AlphaComposite.SrcOver.derive(effectiveOpacity(argb >>> 24, opacity)));
    graphics.setFont(font);
    graphics.setColor(color(argb));
    graphics.drawGlyphVector(glyphVector, x, baseline);
    graphics.setComposite(previous);
  }

  /** 一次完全不透明的面填充；证据用它按真实画家顺序剔除已被上层遮挡的文字。 */
  static final class OpaqueSurfaceDrawV1 {
    final int sequence;
    final UiRect bounds;

    OpaqueSurfaceDrawV1(int sequence, UiRect bounds) {
      this.sequence = sequence;
      this.bounds = bounds;
    }
  }

  /** 一次真实下发给后端的文本及其逻辑边界、字体度量和绘制宽度。 */
  static final class TextDrawV1 {
    final String text;
    final UiRect bounds;
    final String fontKey;
    final int measuredWidth;
    final int measuredHeight;
    final UiTextAlignment alignment;
    final float visualTop;
    final float visualBottom;
    final boolean hasClip;
    final float clipTop;
    final float clipBottom;
    final UiRect clipBounds;
    final boolean clipTopIsScroll;
    final boolean clipBottomIsScroll;
    final int sequence;

    TextDrawV1(
        String text,
        UiRect bounds,
        String fontKey,
        int measuredWidth,
        int measuredHeight,
        UiTextAlignment alignment,
        float visualTop,
        float visualBottom,
        boolean hasClip,
        float clipTop,
        float clipBottom,
        UiRect clipBounds,
        boolean clipTopIsScroll,
        boolean clipBottomIsScroll,
        int sequence) {
      this.text = text;
      this.bounds = bounds;
      this.fontKey = fontKey;
      this.measuredWidth = measuredWidth;
      this.measuredHeight = measuredHeight;
      this.alignment = alignment;
      this.visualTop = visualTop;
      this.visualBottom = visualBottom;
      this.hasClip = hasClip;
      this.clipTop = clipTop;
      this.clipBottom = clipBottom;
      this.clipBounds = clipBounds;
      this.clipTopIsScroll = clipTopIsScroll;
      this.clipBottomIsScroll = clipBottomIsScroll;
      this.sequence = sequence;
    }
  }

  @Override
  public void drawSprite(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
    drawSpriteIfAvailable(resourceKey, bounds, tintArgb, opacity, fitMode);
  }

  @Override
  public boolean drawSpriteIfAvailable(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
    if (!bounds.isPositive()) {
      return false;
    }
    BufferedImage image = image(resourceKey);
    if (image == null) {
      return false;
    }
    float targetWidth = bounds.width();
    float targetHeight = bounds.height();
    if (fitMode == UiTexture.FitMode.FIT) {
      float scale = Math.min(targetWidth / image.getWidth(), targetHeight / image.getHeight());
      targetWidth = image.getWidth() * scale;
      targetHeight = image.getHeight() * scale;
    }
    float x = bounds.x() + (bounds.width() - targetWidth) * 0.5f;
    float y = bounds.y() + (bounds.height() - targetHeight) * 0.5f;
    Composite previous = graphics.getComposite();
    graphics.setComposite(
        AlphaComposite.SrcOver.derive(effectiveOpacity(tintArgb >>> 24, opacity)));
    graphics.drawImage(
        image,
        Math.round(x),
        Math.round(y),
        Math.max(1, Math.round(targetWidth)),
        Math.max(1, Math.round(targetHeight)),
        null);
    graphics.setComposite(previous);
    return true;
  }

  @Override
  public void pushOpacity(float opacity) {
    if (!Float.isFinite(opacity) || opacity < 0f || opacity > 1f) {
      throw new IllegalArgumentException("opacity must be in [0, 1]");
    }
    opacities.addLast(Float.valueOf(opacity));
  }

  @Override
  public void popOpacity() {
    if (!opacities.isEmpty()) {
      opacities.removeLast();
    }
  }

  @Override
  public void pushClip(UiRect clip) {
    pushLogicalClip(clip, false);
  }

  /**
   * 让离线 Java2D 后端与实机 OpenGL 使用同一裁剪语义。
   *
   * <p>此前该后端只继承接口的“全部可见”默认实现，导致几百个公司热力块在预览与视口证据里也逐块测量文字，
   * 既掩盖了实机裁剪优化也无法验证离屏块是否真的跳过绘制。这里按最近一次逻辑裁剪交集判断，不创建几何副本。
   */
  @Override
  public boolean intersectsClip(UiRect bounds) {
    if (bounds == null || !bounds.isPositive()) {
      return false;
    }
    return logicalClip == null || logicalClip.intersects(bounds);
  }

  @Override
  public UiRect currentClipBounds() {
    return logicalClip;
  }

  @Override
  public void pushScrollClip(UiRect clip) {
    pushLogicalClip(clip, true);
  }

  private void pushLogicalClip(UiRect clip, boolean scrollOwner) {
    clips.add(graphics.getClip());
    logicalClipStack.add(logicalClip);
    clipTopScrollStack.add(Boolean.valueOf(logicalClipTopIsScroll));
    clipBottomScrollStack.add(Boolean.valueOf(logicalClipBottomIsScroll));
    if (clip == null || !clip.isPositive()) {
      logicalClip = UiRect.EMPTY;
      logicalClipTopIsScroll = scrollOwner;
      logicalClipBottomIsScroll = scrollOwner;
      graphics.setClip(0, 0, 0, 0);
      return;
    }
    if (logicalClip == null) {
      logicalClip = clip;
      logicalClipTopIsScroll = scrollOwner;
      logicalClipBottomIsScroll = scrollOwner;
    } else {
      float previousTop = logicalClip.y();
      float previousBottom = logicalClip.bottom();
      boolean previousTopIsScroll = logicalClipTopIsScroll;
      boolean previousBottomIsScroll = logicalClipBottomIsScroll;
      logicalClip = logicalClip.intersection(clip);
      if (clip.y() > previousTop) {
        logicalClipTopIsScroll = scrollOwner;
      } else if (clip.y() < previousTop) {
        logicalClipTopIsScroll = previousTopIsScroll;
      } else {
        logicalClipTopIsScroll = previousTopIsScroll || scrollOwner;
      }
      if (clip.bottom() < previousBottom) {
        logicalClipBottomIsScroll = scrollOwner;
      } else if (clip.bottom() > previousBottom) {
        logicalClipBottomIsScroll = previousBottomIsScroll;
      } else {
        logicalClipBottomIsScroll = previousBottomIsScroll || scrollOwner;
      }
    }
    graphics.clipRect(
        Math.round(clip.x()),
        Math.round(clip.y()),
        Math.max(1, Math.round(clip.width())),
        Math.max(1, Math.round(clip.height())));
  }

  @Override
  public void popClip() {
    if (!clips.isEmpty()) {
      graphics.setClip(clips.remove(clips.size() - 1));
    }
    if (!logicalClipStack.isEmpty()) {
      logicalClip = logicalClipStack.remove(logicalClipStack.size() - 1);
    }
    if (!clipTopScrollStack.isEmpty()) {
      logicalClipTopIsScroll =
          clipTopScrollStack.remove(clipTopScrollStack.size() - 1).booleanValue();
    }
    if (!clipBottomScrollStack.isEmpty()) {
      logicalClipBottomIsScroll =
          clipBottomScrollStack.remove(clipBottomScrollStack.size() - 1).booleanValue();
    }
  }

  private Font font(String fontKey) {
    Font cached = fonts.get(fontKey);
    if (cached != null) {
      return cached;
    }
    UiLogicalFontV1.SpecV1 spec = UiLogicalFontV1.resolve(fontKey);
    int previewSize = spec.pixelSize() <= 15 ? spec.pixelSize() + 1 : spec.pixelSize();
    Font created =
        new Font(UiLogicalFontV1.FAMILY, spec.bold() ? Font.BOLD : Font.PLAIN, previewSize);
    fonts.put(fontKey, created);
    return created;
  }

  private float effectiveOpacity(int alphaByte, float opacity) {
    float result = Math.max(0, Math.min(255, alphaByte)) / 255f;
    result *= Math.max(0f, Math.min(1f, opacity));
    for (Float parent : opacities) {
      result *= parent.floatValue();
    }
    return Math.max(0f, Math.min(1f, result));
  }

  private void recordOpaqueSurface(UiRect bounds, int argb, float opacity) {
    if (bounds == null || !bounds.isPositive() || effectiveOpacity(argb >>> 24, opacity) < 0.999f) {
      return;
    }
    opaqueSurfaceDraws.add(new OpaqueSurfaceDrawV1(nextPaintSequence(), bounds));
  }

  private int nextPaintSequence() {
    return paintSequence++;
  }

  private static BufferedImage image(String resourceKey) {
    if (resourceKey == null || resourceKey.trim().isEmpty()) {
      return null;
    }
    if (IMAGES.containsKey(resourceKey)) {
      return IMAGES.get(resourceKey);
    }
    BufferedImage loaded = null;
    String normalized = resourceKey.startsWith("/") ? resourceKey : "/" + resourceKey;
    try (InputStream input = Java2DUiRenderContext.class.getResourceAsStream(normalized)) {
      if (input != null) {
        loaded = ImageIO.read(input);
      }
    } catch (IOException ignored) {
      loaded = null;
    }
    IMAGES.put(resourceKey, loaded);
    return loaded;
  }

  private static Color color(int argb) {
    return new Color(argb, true);
  }
}
