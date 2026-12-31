/*
 * 职责：把观景台左侧大面积透明舷窗、右侧视觉控制卡片、环境摘要、玻璃色调和底部状态条组成生产 retained 页面。
 * 数据流：Presenter 提供已本地化的 PortholeDeckContentV1；本视图只布局节点、把滑杆/开关/色调动作转交内容回调。
 * 不变量：舷窗洞由布局公式测量并返回给宿主壳层挖空；视图不在洞内绘制背景；右侧控件与洞互不重叠。
 * 边界：不读取会话、游戏对象或账务，不计算股价或市场；关闭/返回只调用内容携带的回调。
 * 失败语义：非正尺寸、非法控件身份或非预期控件数量在构造期拒绝；禁用节点不接收输入。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 观景台主内容页的共享 retained 视图。 */
public final class PortholeDeckViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int OUTER_PADDING = 12;
  private static final int COLUMN_GAP = 14;
  private static final int CARD_GAP = 10;
  private static final int CARD_PADDING = 14;
  private static final int CARD_RADIUS = 9;
  private static final int STATUS_HEIGHT = 44;
  private static final int RETURN_HEIGHT = 34;
  private static final int WINDOW_MARGIN = 12;
  private static final int MIN_RIGHT_WIDTH = 300;
  private static final int MAX_RIGHT_WIDTH = 366;
  private static final int CONTROLS_HEIGHT = 230;
  private static final int ENVIRONMENT_HEIGHT = 164;
  private static final float[] TINT_SAMPLE_GLOW_SCALES = {1.00f, 0.72f, 0.46f, 0.24f};
  private static final float[] TINT_SAMPLE_GLOW_ALPHA_FACTORS = {0.18f, 0.30f, 0.52f, 0.78f};

  private final int width;
  private final int height;
  private final Text controlsTitle;
  private final Text modeLabel;
  private final List<SliderRow> sliderRows;
  private final List<ToggleRow> toggleRows;
  private final Text environmentTitle;
  private final List<Text> environmentLabels;
  private final List<Text> environmentValues;
  private final Text tintTitle;
  private final List<TintTile> tintTiles;
  private final List<Text> statusLabels;
  private final List<Text> statusValues;
  private final Button returnButton;
  private final List<UiNode> focusTargets;
  private int selectedTintIndex;

  private UiRect controlsBounds = UiRect.EMPTY;
  private UiRect environmentBounds = UiRect.EMPTY;
  private UiRect tintBounds = UiRect.EMPTY;
  private UiRect statusBounds = UiRect.EMPTY;
  private UiRect portholeOpening = UiRect.EMPTY;

  public PortholeDeckViewV1(int width, int height, PortholeDeckContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("porthole deck view requires positive size");
    }
    this.width = width;
    this.height = height;
    Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "workspace.header");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    controlsTitle = titleText(content.controlsTitle());
    modeLabel =
        new Text(
            UiStyle.of().fillHeight(true),
            content.modeLabel(),
            UiTextStyle.singleLine("default11", 15)
                .alignment(UiTextAlignment.RIGHT)
                .ellipsize(true),
            colors.focus(),
            1f);

    List<SliderRow> createdSliders = new ArrayList<SliderRow>(content.sliders().size());
    for (PortholeDeckContentV1.SliderV1 slider : content.sliders()) {
      final PortholeDeckContentV1.SliderV1 sliderContent = slider;
      Text label =
          new Text(
              UiStyle.of().fillHeight(true),
              slider.label(),
              UiTextStyle.singleLine("default12", 16).ellipsize(true),
              colors.text(),
              1f);
      final Text valueText =
          new Text(
              UiStyle.of().fillHeight(true),
              percentText(slider.percent()),
              UiTextStyle.singleLine("default12bold", 16)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.focus(),
              1f);
      TradingSliderV1 control =
          new TradingSliderV1(
              UiStyle.of().fillWidth(true).height(24),
              0,
              100,
              1,
              slider.percent(),
              new int[] {0, 50, 100},
              colors.focus(),
              colors.rail(),
              colors.info(),
              true,
              new TradingSliderV1.ChangeListener() {
                @Override
                public void changed(int value, boolean committed) {
                  valueText.setText(percentText(value));
                  sliderContent.listener().changed(value, committed);
                }
              });
      UiProductionDataChainV1.bindControl(control, sliderBinding(slider.id()));
      addChild(label);
      addChild(valueText);
      addChild(control);
      createdSliders.add(new SliderRow(slider, label, valueText, control));
    }
    sliderRows = Collections.unmodifiableList(createdSliders);

    List<ToggleRow> createdToggles = new ArrayList<ToggleRow>(content.toggles().size());
    for (PortholeDeckContentV1.ToggleV1 toggle : content.toggles()) {
      Text label =
          new Text(
              UiStyle.of().fillHeight(true),
              toggle.label(),
              UiTextStyle.singleLine("default12", 16).ellipsize(true),
              colors.text(),
              1f);
      UiToggleSwitchV1 control = new UiToggleSwitchV1(toggle.on(), true, toggle.onToggle());
      UiProductionDataChainV1.bindControl(control, toggleBinding(toggle.id()));
      addChild(label);
      addChild(control);
      createdToggles.add(new ToggleRow(toggle, label, control));
    }
    toggleRows = Collections.unmodifiableList(createdToggles);

    environmentTitle = titleText(content.environmentTitle());
    List<Text> createdEnvLabels = new ArrayList<Text>(content.environmentRows().size());
    List<Text> createdEnvValues = new ArrayList<Text>(content.environmentRows().size());
    for (PortholeDeckContentV1.InfoRowV1 row : content.environmentRows()) {
      Text label =
          new Text(
              UiStyle.of().fillHeight(true),
              row.label(),
              UiTextStyle.singleLine("default12", 16).ellipsize(true),
              colors.mutedText(),
              1f);
      Text value =
          new Text(
              UiStyle.of().fillHeight(true),
              row.value(),
              UiTextStyle.singleLine("default12bold", 16)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.text(),
              1f);
      addChild(label);
      addChild(value);
      createdEnvLabels.add(label);
      createdEnvValues.add(value);
    }
    environmentLabels = Collections.unmodifiableList(createdEnvLabels);
    environmentValues = Collections.unmodifiableList(createdEnvValues);

    tintTitle = titleText(content.tintTitle());
    List<TintTile> createdTints = new ArrayList<TintTile>(content.tints().size());
    selectedTintIndex = 0;
    for (int index = 0; index < content.tints().size(); index++) {
      final int tintIndex = index;
      PortholeDeckContentV1.TintV1 tint = content.tints().get(index);
      if (tint.selected()) {
        selectedTintIndex = index;
      }
      Text label =
          new Text(
              UiStyle.of().fillHeight(true),
              tint.label(),
              UiTextStyle.singleLine("default11bold", 15).ellipsize(true),
              colors.text(),
              1f);
      Text caption =
          new Text(
              UiStyle.of().fillHeight(true),
              tint.captionFor(false),
              UiTextStyle.singleLine("default10", 13).ellipsize(true),
              colors.mutedText(),
              1f);
      Button button =
          new Button(
              UiStyle.of(),
              "",
              UiTextStyle.singleLine("default12", 15),
              colors.text(),
              ignored -> {
                selectedTintIndex = tintIndex;
                syncTintSelection();
                content.tints().get(tintIndex).onSelect().run();
                return true;
              },
              false);
      UiProductionDataChainV1.bindControl(button, "@porthole-tint");
      addChild(label);
      addChild(caption);
      addChild(button);
      createdTints.add(new TintTile(tint, label, caption, button));
    }
    tintTiles = Collections.unmodifiableList(createdTints);
    syncTintSelection();

    List<Text> createdStatusLabels = new ArrayList<Text>(content.statusItems().size());
    List<Text> createdStatusValues = new ArrayList<Text>(content.statusItems().size());
    for (PortholeDeckContentV1.StatusItemV1 item : content.statusItems()) {
      Text label =
          new Text(
              UiStyle.of().fillHeight(true),
              item.label(),
              UiTextStyle.singleLine("default10", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      Text value =
          new Text(
              UiStyle.of().fillHeight(true),
              item.value(),
              UiTextStyle.singleLine("default13bold", 18).ellipsize(true),
              colors.text(),
              1f);
      addChild(label);
      addChild(value);
      createdStatusLabels.add(label);
      createdStatusValues.add(value);
    }
    statusLabels = Collections.unmodifiableList(createdStatusLabels);
    statusValues = Collections.unmodifiableList(createdStatusValues);

    returnButton =
        new Button(
            UiStyle.of().fillWidth(true).height(RETURN_HEIGHT).padding(4),
            content.returnLabel(),
            UiTextStyle.singleLine("insignia15LTaa", 18)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 1)
                .ellipsize(false),
            colors.focus(),
            ignored -> {
              content.returnAction().run();
              return true;
            });
    UiProductionDataChainV1.bindControl(returnButton, "@porthole-return");
    addChild(controlsTitle);
    addChild(modeLabel);
    addChild(environmentTitle);
    addChild(tintTitle);
    addChild(returnButton);

    List<UiNode> targets = new ArrayList<UiNode>();
    for (SliderRow row : sliderRows) {
      targets.add(row.control);
    }
    for (ToggleRow row : toggleRows) {
      targets.add(row.control);
    }
    for (TintTile tile : tintTiles) {
      targets.add(tile.button);
    }
    targets.add(returnButton);
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public UiRect portholeBounds() {
    return portholeOpening;
  }

  public List<SliderRow> sliderRows() {
    return sliderRows;
  }

  public List<ToggleRow> toggleRows() {
    return toggleRows;
  }

  public List<TintTile> tintTiles() {
    return tintTiles;
  }

  public Button returnButton() {
    return returnButton;
  }

  UiRect controlsBounds() {
    return controlsBounds;
  }

  UiRect environmentBounds() {
    return environmentBounds;
  }

  UiRect tintBounds() {
    return tintBounds;
  }

  UiRect statusBounds() {
    return statusBounds;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int bx = Math.round(assignedBounds.x());
    int by = Math.round(assignedBounds.y());
    int bw = Math.max(1, Math.round(assignedBounds.width()));
    int bh = Math.max(1, Math.round(assignedBounds.height()));
    int contentX = bx + OUTER_PADDING;
    int contentY = by + OUTER_PADDING;
    int contentW = Math.max(1, bw - OUTER_PADDING * 2);
    int contentH = Math.max(1, bh - OUTER_PADDING * 2);
    int rightW =
        Math.max(MIN_RIGHT_WIDTH, Math.min(MAX_RIGHT_WIDTH, Math.round(contentW * 0.205f)));
    rightW = Math.min(rightW, Math.max(1, contentW / 2));
    int rightX = contentX + contentW - rightW;
    int leftX = contentX;
    int leftW = Math.max(1, rightX - COLUMN_GAP - leftX);
    int leftTop = contentY;
    int leftBottom = contentY + contentH;
    int windowH = Math.max(1, contentH - STATUS_HEIGHT - 10);
    portholeOpening =
        UiRect.of(
            leftX + WINDOW_MARGIN,
            leftTop + WINDOW_MARGIN,
            Math.max(1, leftW - WINDOW_MARGIN * 2),
            Math.max(1, windowH - WINDOW_MARGIN * 2));
    statusBounds = UiRect.of(leftX, leftBottom - STATUS_HEIGHT, leftW, STATUS_HEIGHT);

    int controlsH = Math.min(CONTROLS_HEIGHT, Math.max(170, contentH / 3));
    int environmentH = Math.min(ENVIRONMENT_HEIGHT, Math.max(120, contentH / 4));
    controlsBounds = UiRect.of(rightX, contentY, rightW, controlsH);
    environmentBounds = UiRect.of(rightX, controlsBounds.bottom() + CARD_GAP, rightW, environmentH);
    int tintTop = Math.round(environmentBounds.bottom()) + CARD_GAP;
    int tintH = Math.max(110, leftBottom - RETURN_HEIGHT - CARD_GAP - tintTop);
    tintBounds = UiRect.of(rightX, tintTop, rightW, tintH);
    int returnY = Math.max(tintTop + tintH + CARD_GAP, leftBottom - RETURN_HEIGHT);
    UiLayoutPass.layoutChild(
        returnButton, UiRect.of(rightX, returnY, rightW, RETURN_HEIGHT), context);

    layoutControls(context);
    layoutEnvironment(context);
    layoutTints(context);
    layoutStatus(context);
  }

  private void layoutControls(UiTextMeasureContext context) {
    int x = Math.round(controlsBounds.x()) + CARD_PADDING;
    int y = Math.round(controlsBounds.y()) + 12;
    int w = Math.max(1, Math.round(controlsBounds.width()) - CARD_PADDING * 2);
    int titleWidth = Math.max(1, Math.round(w * 0.56f));
    UiLayoutPass.layoutChild(controlsTitle, UiRect.of(x, y, titleWidth, 22), context);
    UiLayoutPass.layoutChild(
        modeLabel,
        UiRect.of(x + titleWidth + 6, y + 2, Math.max(1, w - titleWidth - 6), 18),
        context);
    y += 30;
    for (SliderRow row : sliderRows) {
      int valueWidth = Math.min(58, Math.max(40, w / 5));
      UiLayoutPass.layoutChild(
          row.label, UiRect.of(x, y, Math.max(1, w - valueWidth - 6), 18), context);
      UiLayoutPass.layoutChild(
          row.valueText, UiRect.of(x + w - valueWidth, y, valueWidth, 18), context);
      UiLayoutPass.layoutChild(row.control, UiRect.of(x, y + 20, w, 24), context);
      y += 50;
    }
    y += 2;
    for (ToggleRow row : toggleRows) {
      UiLayoutPass.layoutChild(row.label, UiRect.of(x, y, Math.max(1, w - 52), 24), context);
      UiLayoutPass.layoutChild(row.control, UiRect.of(x + w - 42, y, 42, 24), context);
      y += 30;
    }
  }

  private void layoutEnvironment(UiTextMeasureContext context) {
    int x = Math.round(environmentBounds.x()) + CARD_PADDING;
    int y = Math.round(environmentBounds.y()) + 12;
    int w = Math.max(1, Math.round(environmentBounds.width()) - CARD_PADDING * 2);
    UiLayoutPass.layoutChild(environmentTitle, UiRect.of(x, y, w, 20), context);
    y += 28;
    for (int index = 0; index < environmentLabels.size(); index++) {
      int labelWidth = Math.round(w * 0.42f);
      UiLayoutPass.layoutChild(
          environmentLabels.get(index), UiRect.of(x, y, labelWidth, 18), context);
      UiLayoutPass.layoutChild(
          environmentValues.get(index),
          UiRect.of(x + labelWidth + 4, y, Math.max(1, w - labelWidth - 4), 18),
          context);
      y += 26;
    }
  }

  private void layoutTints(UiTextMeasureContext context) {
    int x = Math.round(tintBounds.x()) + CARD_PADDING;
    int y = Math.round(tintBounds.y()) + 12;
    int w = Math.max(1, Math.round(tintBounds.width()) - CARD_PADDING * 2);
    UiLayoutPass.layoutChild(tintTitle, UiRect.of(x, y, w, 20), context);
    y += 28;
    int gap = 8;
    int count = Math.max(1, tintTiles.size());
    int tileW = Math.max(1, (w - gap * (count - 1)) / count);
    int tileH = Math.max(84, Math.round(tintBounds.bottom()) - CARD_PADDING - y);
    for (int index = 0; index < tintTiles.size(); index++) {
      TintTile tile = tintTiles.get(index);
      int tx = x + index * (tileW + gap);
      tile.bounds = UiRect.of(tx, y, tileW, tileH);
      int labelX = tx + 30;
      int labelW = Math.max(1, tileW - 36);
      UiLayoutPass.layoutChild(tile.label, UiRect.of(labelX, y + 9, labelW, 15), context);
      UiLayoutPass.layoutChild(tile.caption, UiRect.of(labelX, y + 25, labelW, 13), context);
      UiLayoutPass.layoutChild(tile.button, tile.bounds, context);
    }
  }

  private void layoutStatus(UiTextMeasureContext context) {
    int count = Math.max(1, statusLabels.size());
    int w = Math.max(1, Math.round(statusBounds.width()) / count);
    for (int index = 0; index < statusLabels.size(); index++) {
      int sx = Math.round(statusBounds.x()) + index * w;
      int sw = index == count - 1 ? Math.round(statusBounds.right()) - sx : w;
      UiLayoutPass.layoutChild(
          statusLabels.get(index),
          UiRect.of(sx + 12, Math.round(statusBounds.y()) + 5, Math.max(1, sw - 24), 12),
          context);
      UiLayoutPass.layoutChild(
          statusValues.get(index),
          UiRect.of(sx + 12, Math.round(statusBounds.y()) + 17, Math.max(1, sw - 24), 18),
          context);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    paintCard(context, controlsBounds, colors);
    paintCard(context, environmentBounds, colors);
    paintCard(context, tintBounds, colors);
    paintStatus(context, colors);
    paintTints(context, colors);
    super.paint(context);
  }

  private static void paintCard(UiRenderContext context, UiRect bounds, UiTheme.Colors colors) {
    if (!bounds.isPositive()) {
      return;
    }
    UiRoundedGlassPaintV1.fillPanel(context, bounds, colors.surface(), 1f, CARD_RADIUS);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds, colors.border(), 0.34f, 1f, CARD_RADIUS);
  }

  private void paintStatus(UiRenderContext context, UiTheme.Colors colors) {
    if (!statusBounds.isPositive()) {
      return;
    }
    UiRoundedGlassPaintV1.fillPanel(context, statusBounds, colors.surface(), 1f, CARD_RADIUS);
    UiRoundedGlassPaintV1.outlinePanel(
        context, statusBounds, colors.border(), 0.34f, 1f, CARD_RADIUS);
    int count = Math.max(1, statusLabels.size());
    for (int index = 1; index < count; index++) {
      float x = statusBounds.x() + statusBounds.width() * index / count;
      context.fill(
          UiRect.of(x, statusBounds.y() + 8f, 1f, Math.max(1f, statusBounds.height() - 16f)),
          colors.border(),
          0.26f);
    }
  }

  private void paintTints(UiRenderContext context, UiTheme.Colors colors) {
    for (int index = 0; index < tintTiles.size(); index++) {
      TintTile tile = tintTiles.get(index);
      if (!tile.bounds.isPositive()) {
        continue;
      }
      boolean selected = index == selectedTintIndex;
      UiRoundedGlassPaintV1.fillPanel(
          context, tile.bounds, selected ? colors.surface() : colors.surfaceAlternate(), 1f, 7f);
      UiRoundedGlassPaintV1.outlinePanel(
          context,
          tile.bounds,
          selected ? colors.focus() : colors.border(),
          selected ? 0.86f : 0.32f,
          selected ? 1.5f : 1f,
          7f);
      paintTintSpecimen(context, colors, tile, selected);
      float swatchX = tile.bounds.x() + 16f;
      float swatchY = tile.bounds.y() + 17f;
      UiRoundedGlassPaintV1.fillCircle(
          context, swatchX, swatchY, 6.5f, tile.tint.swatchRgb(), 0.98f);
      UiRoundedGlassPaintV1.outlineCircle(
          context, swatchX, swatchY, 6.5f, selected ? colors.focus() : colors.border(), 0.72f, 1f);
    }
  }

  /**
   * 在每张色调卡内绘制独立的玻璃材质小样。
   *
   * <p>卡片不再整块铺浅蓝底再用一条斜白线假装反光；小样只用当前预设色与主题表面混合成一块 局部玻璃板，并在板内叠四层柔和椭圆高光和一枚低透明度边角光斑。这样玩家看到的是所选玻璃
   * 材质本身，且高光完整位于样本安全区内，不会跨过标签、边框或其它卡片。
   */
  private static void paintTintSpecimen(
      UiRenderContext context, UiTheme.Colors colors, TintTile tile, boolean selected) {
    float left = tile.bounds.x() + 10f;
    float top = tile.bounds.y() + 50f;
    float width = Math.max(1f, tile.bounds.width() - 20f);
    float height = Math.max(1f, tile.bounds.height() - 62f);
    if (width < 20f || height < 28f) {
      return;
    }
    UiRect specimen = UiRect.of(left, top, width, height);
    int tintRgb = tile.tint.swatchRgb();
    float tintMix = colors.isDarkMode() ? (selected ? 0.38f : 0.27f) : (selected ? 0.28f : 0.18f);
    int fill = TradingWorkstationPaletteV1.mixRgb(colors.surface(), tintRgb, tintMix);
    UiRoundedGlassPaintV1.fill(context, specimen, fill, 0.96f, 6f);
    UiRoundedGlassPaintV1.outline(context, specimen, tintRgb, selected ? 0.68f : 0.38f, 1f, 6f);

    int glowColor = TradingWorkstationPaletteV1.FLOW_CORE;
    float glowWidth = width * 0.58f;
    float glowHeight = Math.min(24f, Math.max(9f, height * 0.11f));
    float glowCenterX = left + width * 0.45f;
    float glowCenterY = top + height * 0.30f;
    float baseAlpha = selected ? 0.20f : 0.13f;
    for (int layer = 0; layer < TINT_SAMPLE_GLOW_SCALES.length; layer++) {
      float scale = TINT_SAMPLE_GLOW_SCALES[layer];
      float layerWidth = glowWidth * scale;
      float layerHeight = glowHeight * scale;
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(
              glowCenterX - layerWidth * 0.5f,
              glowCenterY - layerHeight * 0.5f,
              layerWidth,
              layerHeight),
          glowColor,
          baseAlpha * TINT_SAMPLE_GLOW_ALPHA_FACTORS[layer],
          layerHeight * 0.5f);
    }
    float dotRadius = Math.min(6.5f, Math.max(3f, width * 0.085f));
    UiRoundedGlassPaintV1.fillCircle(
        context,
        left + width * 0.76f,
        top + height * 0.73f,
        dotRadius,
        glowColor,
        selected ? 0.11f : 0.07f);
  }

  private void syncTintSelection() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    for (int index = 0; index < tintTiles.size(); index++) {
      TintTile tile = tintTiles.get(index);
      boolean selected = index == selectedTintIndex;
      tile.button.setSelected(selected);
      if (tile.caption != null) {
        tile.caption.setText(tile.tint.captionFor(selected));
        tile.caption.setColorArgb(selected ? colors.focus() : colors.mutedText());
      }
    }
    invalidate(bounds());
  }

  private static Text titleText(String value) {
    return new Text(
        UiStyle.of().fillHeight(true),
        value,
        UiTextStyle.singleLine("insignia15LTaa", 20).ellipsize(true),
        UiTheme.defaults().colors().text(),
        1f);
  }

  private static String percentText(int value) {
    return value + "%";
  }

  private static String sliderBinding(String id) {
    if ("glass-reflection".equals(id)) {
      return "@porthole-glass-reflection";
    }
    if ("flow-speed".equals(id)) {
      return "@porthole-flow-speed";
    }
    throw new IllegalArgumentException("unknown porthole slider id: " + id);
  }

  private static String toggleBinding(String id) {
    if ("dynamic-light".equals(id)) {
      return "@porthole-toggle-dynamic-light";
    }
    if ("frame-highlight".equals(id)) {
      return "@porthole-toggle-frame-highlight";
    }
    throw new IllegalArgumentException("unknown porthole toggle id: " + id);
  }

  /** 一行滑杆的保留节点；值文本在拖动期间同步刷新。 */
  public static final class SliderRow {
    private final PortholeDeckContentV1.SliderV1 content;
    private final Text label;
    private final Text valueText;
    private final TradingSliderV1 control;

    private SliderRow(
        PortholeDeckContentV1.SliderV1 content,
        Text label,
        Text valueText,
        TradingSliderV1 control) {
      this.content = content;
      this.label = label;
      this.valueText = valueText;
      this.control = control;
    }

    public PortholeDeckContentV1.SliderV1 content() {
      return content;
    }

    public TradingSliderV1 control() {
      return control;
    }

    public Text valueText() {
      return valueText;
    }
  }

  /** 一行开关的保留节点。 */
  public static final class ToggleRow {
    private final PortholeDeckContentV1.ToggleV1 content;
    private final Text label;
    private final UiToggleSwitchV1 control;

    private ToggleRow(
        PortholeDeckContentV1.ToggleV1 content, Text label, UiToggleSwitchV1 control) {
      this.content = content;
      this.label = label;
      this.control = control;
    }

    public PortholeDeckContentV1.ToggleV1 content() {
      return content;
    }

    public UiToggleSwitchV1 control() {
      return control;
    }
  }

  /** 一张玻璃色调预设卡片的保留节点。 */
  public static final class TintTile {
    private final PortholeDeckContentV1.TintV1 tint;
    private final Text label;
    private final Text caption;
    private final Button button;
    private UiRect bounds = UiRect.EMPTY;

    private TintTile(PortholeDeckContentV1.TintV1 tint, Text label, Text caption, Button button) {
      this.tint = tint;
      this.label = label;
      this.caption = caption;
      this.button = button;
    }

    public PortholeDeckContentV1.TintV1 tint() {
      return tint;
    }

    public Button button() {
      return button;
    }
  }
}
