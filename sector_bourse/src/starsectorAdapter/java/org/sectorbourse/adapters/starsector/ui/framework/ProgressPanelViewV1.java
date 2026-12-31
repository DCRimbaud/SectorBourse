/*
 * 职责：把进度面板内容绘制为实心白色卡片，每行包含标签、数值和同语义进度条。
 * 输入/输出：参考宽度与 UiProgressPanelContentV1 输出 retained 面板；不承载点击动作。
 * 不变量：所有行等高排列；填充宽度严格由输入进度决定；文字与数值始终限制在本行内。
 * 边界：不计算业务比例、不读取模型或主题配置状态，只使用当前不可变 UiTheme 语义色。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户风险与公司覆盖率共用的进度条面板。 */
public final class ProgressPanelViewV1 extends UiContainer {
  private static final int PADDING = 12;
  private static final int TITLE_HEIGHT = 22;
  private static final int ROW_HEIGHT = 36;
  private static final int ROW_GAP = 4;

  private final int preferredWidth;
  private final UiProgressPanelContentV1 content;
  private final Text title;
  private final List<ProgressRowView> rows;
  private final int desiredHeight;

  public ProgressPanelViewV1(int preferredWidth, UiProgressPanelContentV1 content) {
    super(UiStyle.of().fillWidth(true));
    if (preferredWidth <= 0) {
      throw new IllegalArgumentException("progress panel reference width must be positive");
    }
    this.preferredWidth = preferredWidth;
    this.content = Objects.requireNonNull(content, "content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    title =
        new Text(
            UiStyle.of().fillWidth(true),
            content.title(),
            UiTextStyle.singleLine("insignia15LTaa", 17).wrap(true, 2).ellipsize(false),
            colors.mutedText(),
            1f);
    if (!content.title().isEmpty()) {
      addChild(title);
    }
    List<ProgressRowView> created = new ArrayList<ProgressRowView>(content.rows().size());
    for (UiProgressPanelContentV1.RowV1 row : content.rows()) {
      ProgressRowView node = new ProgressRowView(row);
      created.add(node);
      addChild(node);
    }
    rows = Collections.unmodifiableList(created);
    desiredHeight =
        PADDING * 2
            + (content.title().isEmpty() ? 0 : TITLE_HEIGHT + 6)
            + rows.size() * ROW_HEIGHT
            + Math.max(0, rows.size() - 1) * ROW_GAP;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x()) + PADDING;
    int y = Math.round(assignedBounds.y()) + PADDING;
    int width = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    if (!content.title().isEmpty()) {
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, width, TITLE_HEIGHT), context);
      y += TITLE_HEIGHT + 6;
    }
    for (ProgressRowView row : rows) {
      UiLayoutPass.layoutChild(row, UiRect.of(x, y, width, ROW_HEIGHT), context);
      y += ROW_HEIGHT + ROW_GAP;
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (bounds().isPositive()) {
      UiTheme.Colors colors = context.theme().colors();
      float radius = UiRoundedGlassPaintV1.CARD_RADIUS;
      UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.surface(), 1f, radius);
      UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.border(), 0.48f, 1f, radius);
    }
    super.paint(context);
  }

  private static final class ProgressRowView extends UiContainer {
    private final UiProgressPanelContentV1.RowV1 row;
    private final Text label;
    private final Text value;

    private ProgressRowView(UiProgressPanelContentV1.RowV1 row) {
      super(UiStyle.of().fillWidth(true).height(ROW_HEIGHT));
      this.row = Objects.requireNonNull(row, "row");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      label =
          new Text(
              UiStyle.weight(0.62f).fillHeight(true),
              row.label(),
              UiTextStyle.singleLine("default", 13).ellipsize(true),
              colors.text(),
              1f);
      value =
          new Text(
              UiStyle.weight(0.38f).fillHeight(true),
              row.value(),
              UiTextStyle.singleLine("default", 13)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              row.tone().argb(colors),
              1f);
      addChild(label);
      addChild(value);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      int valueWidth = Math.max(1, Math.round(width * 0.38f));
      int labelWidth = Math.max(1, width - valueWidth - 6);
      UiLayoutPass.layoutChild(
          label, UiRect.of(assignedBounds.x(), assignedBounds.y(), labelWidth, 19), context);
      UiLayoutPass.layoutChild(
          value,
          UiRect.of(assignedBounds.x() + labelWidth + 6, assignedBounds.y(), valueWidth, 19),
          context);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 200, ROW_HEIGHT);
    }

    @Override
    public void paint(UiRenderContext context) {
      Objects.requireNonNull(context, "context");
      if (bounds().isPositive()) {
        UiTheme.Colors colors = context.theme().colors();
        float trackY = bounds().bottom() - 9f;
        UiRect track = UiRect.of(bounds().x(), trackY, bounds().width(), 5f);
        UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 2.5f);
        float fillWidth = Math.max(4f, track.width() * row.progress());
        UiRoundedGlassPaintV1.fillArmor(
            context,
            UiRect.of(track.x(), track.y(), Math.min(track.width(), fillWidth), track.height()),
            row.tone().argb(colors),
            0.94f,
            2.5f);
      }
      super.paint(context);
    }
  }
}
