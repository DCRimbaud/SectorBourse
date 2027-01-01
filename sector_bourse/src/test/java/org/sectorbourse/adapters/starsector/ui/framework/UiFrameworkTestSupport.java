/*
 * 测试职责：提供 Starsector UI framework 测试的最小受控上下文。
 * 边界：仅测试使用，不启动游戏、不读取正式 UI 资源或持久化状态。
 */
/*
 * 职责：为 framework 测试提供可控自然尺寸叶子和绘制 clip 记录器。
 * 边界：测试替身不加载游戏、主题资源、持久化或业务状态；动画时间可以显式固定。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class UiFrameworkTestSupport {
  private UiFrameworkTestSupport() {}

  static final class NaturalNode extends UiNode {
    private final int preferredWidth;
    private final int preferredHeight;

    NaturalNode(UiStyle style, int preferredWidth, int preferredHeight) {
      super(style);
      this.preferredWidth = Math.max(0, preferredWidth);
      this.preferredHeight = Math.max(0, preferredHeight);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return MeasureResult.of(preferredWidth, preferredHeight);
    }
  }

  static final class RecordingRenderContext implements UiRenderContext {
    private final UiTheme theme;
    private final long animationTimeNanos;
    private final Map<String, String> displayTextOverrides;
    private final List<UiRect> pushedClips = new ArrayList<UiRect>();
    private final List<String> fills = new ArrayList<String>();
    private final List<UiRect> fillBounds = new ArrayList<UiRect>();
    private final List<String> roundedFills = new ArrayList<String>();
    private final List<UiRect> chamferedFillBounds = new ArrayList<UiRect>();
    private final List<String> chamferedFills = new ArrayList<String>();
    private final List<String> roundedHoleFills = new ArrayList<String>();
    private final List<String> chamferedRoundedHoleFills = new ArrayList<String>();
    // 舷窗测试既要保留可读调用摘要，也要保留结构化孔位；字符串里的浮点格式会随追加的外框安全带变化，
    // 直接拿原始 hole 文本做 contains 会把“正确的扩孔”误判成回归，这里单独记录后端真实收到的孔矩形。
    private final List<UiRect> chamferedRoundedHoleBounds = new ArrayList<UiRect>();
    private final List<String> chamferedRectHoleFills = new ArrayList<String>();
    private final List<String> roundedStrokes = new ArrayList<String>();
    private final List<String> chamferedStrokes = new ArrayList<String>();
    private final List<String> lines = new ArrayList<String>();
    private final List<LineSegment> lineSegments = new ArrayList<LineSegment>();
    private final List<String> strokes = new ArrayList<String>();
    private final List<String> sprites = new ArrayList<String>();
    private final List<String> ninePatches = new ArrayList<String>();
    private final List<String> texts = new ArrayList<String>();
    private final List<UiRect> textBounds = new ArrayList<UiRect>();
    private int popCount;
    private int textWidthCalls;

    RecordingRenderContext(UiTheme theme) {
      this(theme, 0L, Collections.<String, String>emptyMap());
    }

    RecordingRenderContext(UiTheme theme, long animationTimeNanos) {
      this(theme, animationTimeNanos, Collections.<String, String>emptyMap());
    }

    RecordingRenderContext(UiTheme theme, Map<String, String> displayTextOverrides) {
      this(theme, 0L, displayTextOverrides);
    }

    RecordingRenderContext(
        UiTheme theme, long animationTimeNanos, Map<String, String> displayTextOverrides) {
      this.theme = theme;
      this.animationTimeNanos = animationTimeNanos;
      this.displayTextOverrides =
          Collections.unmodifiableMap(
              displayTextOverrides == null
                  ? Collections.<String, String>emptyMap()
                  : new HashMap<String, String>(displayTextOverrides));
    }

    @Override
    public String displayText(String text) {
      // 测试上下文模拟预览后端切换语言：测量和裁剪前必须先替换整段显示文本。
      String checked = Objects.requireNonNull(text, "text");
      String mapped = displayTextOverrides.get(checked);
      return mapped == null ? checked : mapped;
    }

    @Override
    public UiTheme theme() {
      return theme;
    }

    @Override
    public long animationTimeNanos() {
      return animationTimeNanos;
    }

    @Override
    public void fill(UiRect bounds, int argb, float opacity) {
      fillBounds.add(bounds);
      fills.add(bounds + ":" + Integer.toHexString(argb) + ":" + opacity);
    }

    @Override
    public void fillBatch(List<UiRect> bounds, int argb, float opacity) {
      if (bounds != null) {
        for (UiRect rect : bounds) {
          fill(rect, argb, opacity);
        }
      }
    }

    @Override
    public void fillRounded(UiRect bounds, float radius, int argb, float opacity) {
      roundedFills.add(bounds + ":r=" + radius + ":" + Integer.toHexString(argb) + ":" + opacity);
      fill(bounds, argb, opacity);
    }

    @Override
    public void fillRoundedWithHole(
        UiRect outerBounds,
        float outerRadius,
        UiRect holeBounds,
        float holeRadius,
        int argb,
        float opacity) {
      roundedHoleFills.add(
          outerBounds
              + ":ro="
              + outerRadius
              + ">"
              + holeBounds
              + ":rh="
              + holeRadius
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + opacity);
      fillRounded(outerBounds, outerRadius, argb, opacity);
    }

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
      chamferedRoundedHoleFills.add(
          outerBounds
              + ":cuts="
              + topLeftCut
              + "/"
              + topRightCut
              + "/"
              + bottomRightCut
              + "/"
              + bottomLeftCut
              + ">"
              + holeBounds
              + ":rh="
              + holeRadius
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + opacity);
      chamferedRoundedHoleBounds.add(holeBounds);
      recordChamferedSurface(
          outerBounds,
          "cuts="
              + topLeftCut
              + "/"
              + topRightCut
              + "/"
              + bottomRightCut
              + "/"
              + bottomLeftCut
              + ">hole="
              + holeBounds
              + ":rh="
              + holeRadius,
          argb,
          opacity);
      chamferedFillBounds.add(outerBounds);
    }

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
      chamferedRectHoleFills.add(
          outerBounds
              + ":cuts="
              + topLeftCut
              + "/"
              + topRightCut
              + "/"
              + bottomRightCut
              + "/"
              + bottomLeftCut
              + ">"
              + firstHole
              + "|"
              + secondHole
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + opacity);
      recordChamferedSurface(
          outerBounds,
          "cuts="
              + topLeftCut
              + "/"
              + topRightCut
              + "/"
              + bottomRightCut
              + "/"
              + bottomLeftCut
              + ">holes="
              + firstHole
              + "|"
              + secondHole,
          argb,
          opacity);
      chamferedFillBounds.add(outerBounds);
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
      recordChamferedSurface(
          bounds,
          "cuts=" + topLeftCut + "/" + topRightCut + "/" + bottomRightCut + "/" + bottomLeftCut,
          argb,
          opacity);
      chamferedFillBounds.add(bounds);
    }

    @Override
    public void drawLine(
        float x1, float y1, float x2, float y2, int argb, float width, float opacity) {
      lineSegments.add(new LineSegment(x1, y1, x2, y2));
      lines.add(
          x1
              + ","
              + y1
              + "->"
              + x2
              + ","
              + y2
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + width
              + ":"
              + opacity);
    }

    @Override
    public void drawLines(List<LineSegment> segments, int argb, float width, float opacity) {
      if (segments != null) {
        for (LineSegment line : segments) {
          if (line != null) {
            drawLine(line.x1(), line.y1(), line.x2(), line.y2(), argb, width, opacity);
          }
        }
      }
    }

    @Override
    public void stroke(UiRect bounds, int argb, float borderWidth, float opacity) {
      strokes.add(bounds + ":" + Integer.toHexString(argb) + ":" + borderWidth + ":" + opacity);
    }

    @Override
    public void strokeRounded(
        UiRect bounds, float radius, int argb, float borderWidth, float opacity) {
      roundedStrokes.add(
          bounds
              + ":r="
              + radius
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + borderWidth
              + ":"
              + opacity);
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
      chamferedStrokes.add(
          bounds
              + ":cuts="
              + topLeftCut
              + "/"
              + topRightCut
              + "/"
              + bottomRightCut
              + "/"
              + bottomLeftCut
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + borderWidth
              + ":"
              + opacity);
    }

    private void recordChamferedSurface(UiRect bounds, String geometry, int argb, float opacity) {
      fillBounds.add(bounds);
      String colorAndOpacity = ":" + Integer.toHexString(argb) + ":" + opacity;
      fills.add(bounds + colorAndOpacity);
      chamferedFills.add(bounds + ":" + geometry + colorAndOpacity);
    }

    @Override
    public float textWidth(String text, String fontKey) {
      textWidthCalls++;
      float width = 0f;
      for (int offset = 0; offset < text.length(); ) {
        int codePoint = text.codePointAt(offset);
        width += codePoint < 128 ? 7f : 14f;
        offset += Character.charCount(codePoint);
      }
      return width;
    }

    int textWidthCalls() {
      return textWidthCalls;
    }

    @Override
    public void drawText(
        String text,
        UiRect bounds,
        String fontKey,
        int argb,
        float opacity,
        UiTextAlignment alignment) {
      textBounds.add(bounds);
      texts.add(
          text
              + ":"
              + bounds
              + ":"
              + fontKey
              + ":"
              + Integer.toHexString(argb)
              + ":"
              + opacity
              + ":"
              + alignment);
    }

    @Override
    public void drawSprite(
        String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
      sprites.add(resourceKey + ":" + bounds + ":" + tintArgb + ":" + opacity + ":" + fitMode);
    }

    @Override
    public void drawNinePatch(
        String resourceKey, UiRect bounds, UiInsets slices, int tintArgb, float opacity) {
      ninePatches.add(resourceKey + ":" + bounds + ":" + slices + ":" + tintArgb + ":" + opacity);
    }

    @Override
    public void drawNinePatch(
        String resourceKey,
        UiRect bounds,
        UiInsets slices,
        int tintArgb,
        float opacity,
        UiBlendMode blendMode) {
      ninePatches.add(
          resourceKey
              + ":"
              + bounds
              + ":"
              + slices
              + ":"
              + tintArgb
              + ":"
              + opacity
              + ":"
              + blendMode);
    }

    @Override
    public void pushClip(UiRect clip) {
      pushedClips.add(clip);
    }

    @Override
    public void popClip() {
      popCount++;
    }

    List<UiRect> pushedClips() {
      return Collections.unmodifiableList(pushedClips);
    }

    int popCount() {
      return popCount;
    }

    List<String> fills() {
      return Collections.unmodifiableList(fills);
    }

    List<UiRect> fillBounds() {
      return Collections.unmodifiableList(fillBounds);
    }

    List<String> roundedFills() {
      return Collections.unmodifiableList(roundedFills);
    }

    List<UiRect> chamferedFillBounds() {
      return Collections.unmodifiableList(chamferedFillBounds);
    }

    List<String> chamferedFills() {
      return Collections.unmodifiableList(chamferedFills);
    }

    List<String> roundedHoleFills() {
      return Collections.unmodifiableList(roundedHoleFills);
    }

    List<String> chamferedRoundedHoleFills() {
      return Collections.unmodifiableList(chamferedRoundedHoleFills);
    }

    List<UiRect> chamferedRoundedHoleBounds() {
      return Collections.unmodifiableList(chamferedRoundedHoleBounds);
    }

    List<String> chamferedRectHoleFills() {
      return Collections.unmodifiableList(chamferedRectHoleFills);
    }

    List<String> roundedStrokes() {
      return Collections.unmodifiableList(roundedStrokes);
    }

    List<String> chamferedStrokes() {
      return Collections.unmodifiableList(chamferedStrokes);
    }

    List<String> lines() {
      return Collections.unmodifiableList(lines);
    }

    List<LineSegment> lineSegments() {
      return Collections.unmodifiableList(lineSegments);
    }

    List<String> strokes() {
      return Collections.unmodifiableList(strokes);
    }

    List<String> sprites() {
      return Collections.unmodifiableList(sprites);
    }

    List<String> ninePatches() {
      return Collections.unmodifiableList(ninePatches);
    }

    List<String> texts() {
      return Collections.unmodifiableList(texts);
    }

    List<UiRect> textBounds() {
      return Collections.unmodifiableList(textBounds);
    }
  }
}
