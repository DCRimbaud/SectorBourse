/*
 * 职责：绘制同一行内的多段语义色文本，用于紧凑读数中的涨跌数值着色。
 * 边界：只读富文本规格和当前文本度量，不解析业务、不改布局、不产生命中。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单行富文本 retained 节点。 */
final class InlineTextNodeV1 extends UiNode {
  private final List<TradingFormContentV1.SpanV1> spans;
  private final UiTextStyle textStyle;
  private final UiTextAlignment alignment;

  InlineTextNodeV1(
      UiStyle style,
      List<TradingFormContentV1.SpanV1> spans,
      UiTextStyle textStyle,
      UiTextAlignment alignment) {
    super(Objects.requireNonNull(style, "style"));
    List<TradingFormContentV1.SpanV1> copied = new ArrayList<TradingFormContentV1.SpanV1>();
    for (TradingFormContentV1.SpanV1 span : Objects.requireNonNull(spans, "spans")) {
      copied.add(Objects.requireNonNull(span, "span"));
    }
    if (copied.isEmpty()) {
      throw new IllegalArgumentException("inline text requires at least one span");
    }
    this.spans = Collections.unmodifiableList(copied);
    this.textStyle = Objects.requireNonNull(textStyle, "textStyle").alignment(UiTextAlignment.LEFT);
    this.alignment = Objects.requireNonNull(alignment, "alignment");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    UiTextMeasureContext measured = context == null ? UiTextMeasureContext.FALLBACK : context;
    float width = 0f;
    for (TradingFormContentV1.SpanV1 span : spans) {
      width += spanWidth(measured, span.text());
    }
    int desiredWidth = Math.max(1, (int) Math.ceil(width));
    int desiredHeight = Math.max(1, UiTextLayoutEngineV1.lineHeight(textStyle, measured));
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    float total = 0f;
    for (TradingFormContentV1.SpanV1 span : spans) {
      total += spanWidth(context, span.text());
    }
    float x =
        alignment == UiTextAlignment.RIGHT
            ? bounds().right() - total
            : alignment == UiTextAlignment.CENTER
                ? bounds().x() + (bounds().width() - total) * 0.5f
                : bounds().x();
    int lineHeight = UiTextLayoutEngineV1.lineHeight(textStyle, context);
    float y = bounds().y() + Math.max(0f, (bounds().height() - lineHeight) * 0.5f);
    context.pushClip(bounds());
    try {
      for (TradingFormContentV1.SpanV1 span : spans) {
        float width = spanWidth(context, span.text());
        if (width > 0f) {
          context.drawText(
              span.text(),
              UiRect.of(x, y, Math.max(1f, width + 1f), lineHeight),
              textStyle.fontKey(),
              span.tone().argb(),
              1f,
              UiTextAlignment.LEFT);
          x += width;
        }
      }
    } finally {
      context.popClip();
    }
  }

  private float spanWidth(UiTextMeasureContext context, String text) {
    float measured = context.textWidth(text, textStyle.fontKey());
    return Float.isFinite(measured) && measured > 0f ? measured : 0f;
  }

  private float spanWidth(UiRenderContext context, String text) {
    float measured = context.textWidth(text, textStyle.fontKey());
    return Float.isFinite(measured) && measured > 0f ? measured : 0f;
  }
}
