/*
 * 职责：把 TradingFormContentV1 解释为同一棵 retained 文本、按钮、输入框、滑杆和间距节点树。
 * 输入/输出：不可变内容规格输出可测量、可绘制、可聚焦的表单视图；动作只调用内容回调。
 * 不变量：动作和滑杆 ID 在视图内唯一；按钮按真实文本测量；滑杆全部由 TradingSliderV1 承担。
 * 边界：不读取业务状态、不格式化文案、不执行交易；不拥有滚动或 Modal 生命周期。
 * 失败语义：重复 ID、未知查询或非法块类型立即拒绝；禁用按钮不接受输入。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

/** 交易票据、侧栏和卡片共用的保留表单视图。 */
public final class TradingFormViewV1 extends UiContainer {
  private final Column column;
  private final Map<String, Button> actions;
  private final Map<String, TradingTextFieldV1> textFields;
  private final Map<String, TradingSliderV1> sliders;
  private final Map<String, Text> texts;
  private final List<UiNode> focusTargets;

  /** 使用零内边距和零间距创建表单。 */
  public TradingFormViewV1(TradingFormContentV1 content) {
    this(content, 0, 0);
  }

  /** 使用显式内边距和纵向间距创建表单。 */
  public TradingFormViewV1(TradingFormContentV1 content, int padding, int gap) {
    super(UiStyle.of().fillWidth(true));
    if (padding < 0 || gap < 0) {
      throw new IllegalArgumentException("padding and gap must be non-negative");
    }
    TradingFormContentV1 checked = Objects.requireNonNull(content, "content");
    Map<String, Button> createdActions = new LinkedHashMap<String, Button>();
    Map<String, TradingTextFieldV1> createdTextFields =
        new LinkedHashMap<String, TradingTextFieldV1>();
    Map<String, TradingSliderV1> createdSliders = new LinkedHashMap<String, TradingSliderV1>();
    Map<String, Text> createdTexts = new LinkedHashMap<String, Text>();
    List<UiNode> createdFocusTargets = new ArrayList<UiNode>();
    column =
        new Column(
            UiStyle.of()
                .fillWidth(true)
                .padding(TradingWorkstationMetricsV1.snap(padding))
                .gap(TradingWorkstationMetricsV1.snap(gap)));
    for (TradingFormContentV1.BlockV1 block : checked.blocks()) {
      column.addChild(
          createBlock(
              block,
              createdActions,
              createdTextFields,
              createdSliders,
              createdTexts,
              createdFocusTargets));
    }
    actions = Collections.unmodifiableMap(createdActions);
    textFields = Collections.unmodifiableMap(createdTextFields);
    sliders = Collections.unmodifiableMap(createdSliders);
    texts = Collections.unmodifiableMap(createdTexts);
    focusTargets = Collections.unmodifiableList(createdFocusTargets);
    addChild(column);
  }

  public Button action(String id) {
    Button button = actions.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown trading form action: " + id);
    }
    return button;
  }

  public boolean hasAction(String id) {
    return actions.containsKey(id);
  }

  public TradingTextFieldV1 textField(String id) {
    TradingTextFieldV1 field = textFields.get(id);
    if (field == null) {
      throw new IllegalArgumentException("unknown trading form text field: " + id);
    }
    return field;
  }

  public boolean hasTextField(String id) {
    return textFields.containsKey(id);
  }

  public TradingSliderV1 slider(String id) {
    TradingSliderV1 slider = sliders.get(id);
    if (slider == null) {
      throw new IllegalArgumentException("unknown trading form slider: " + id);
    }
    return slider;
  }

  public Text text(String id) {
    Text text = texts.get(id);
    if (text == null) {
      throw new IllegalArgumentException("unknown trading form text: " + id);
    }
    return text;
  }

  public boolean hasText(String id) {
    return texts.containsKey(id);
  }

  public boolean hasSlider(String id) {
    return sliders.containsKey(id);
  }

  public java.util.Set<String> actionIds() {
    return Collections.unmodifiableSet(actions.keySet());
  }

  public java.util.Set<String> sliderIds() {
    return Collections.unmodifiableSet(sliders.keySet());
  }

  public java.util.Set<String> textFieldIds() {
    return Collections.unmodifiableSet(textFields.keySet());
  }

  public java.util.Set<String> textIds() {
    return Collections.unmodifiableSet(texts.keySet());
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned buttons are retained nodes owned by this form.")
  public List<Button> buttons() {
    return Collections.unmodifiableList(new ArrayList<Button>(actions.values()));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned fields are retained nodes owned by this form.")
  public List<TradingTextFieldV1> textFields() {
    return Collections.unmodifiableList(new ArrayList<TradingTextFieldV1>(textFields.values()));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned sliders are retained nodes owned by this form.")
  public List<TradingSliderV1> sliders() {
    return Collections.unmodifiableList(new ArrayList<TradingSliderV1>(sliders.values()));
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return column.measure(widthSpec, heightSpec, context);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(column, assignedBounds, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  private UiNode createBlock(
      TradingFormContentV1.BlockV1 block,
      Map<String, Button> createdActions,
      Map<String, TradingTextFieldV1> createdTextFields,
      Map<String, TradingSliderV1> createdSliders,
      Map<String, Text> createdTexts,
      List<UiNode> createdFocusTargets) {
    if (block instanceof TradingFormContentV1.GroupBlockV1) {
      TradingFormContentV1.GroupBlockV1 group = (TradingFormContentV1.GroupBlockV1) block;
      TradingFormGroupViewV1 groupView = new TradingFormGroupViewV1(group.tone());
      for (TradingFormContentV1.BlockV1 child : group.blocks()) {
        groupView.addBlock(
            createBlock(
                child,
                createdActions,
                createdTextFields,
                createdSliders,
                createdTexts,
                createdFocusTargets));
      }
      return groupView;
    }
    if (block instanceof TradingFormContentV1.TextBlockV1) {
      TradingFormContentV1.TextBlockV1 text = (TradingFormContentV1.TextBlockV1) block;
      Text node =
          new Text(
              UiStyle.of().fillWidth(true),
              text.text(),
              textStyle(text.role(), text.alignment()),
              text.colorArgb() != 0 ? text.colorArgb() : text.tone().argb(),
              1f,
              text.highlights());
      if (!text.id().isEmpty()) {
        if (createdActions.containsKey(text.id())
            || createdTextFields.containsKey(text.id())
            || createdSliders.containsKey(text.id())
            || createdTexts.put(text.id(), node) != null) {
          throw new IllegalArgumentException("duplicate trading form identifier: " + text.id());
        }
      }
      return node;
    }
    if (block instanceof TradingFormContentV1.InlineTextBlockV1) {
      TradingFormContentV1.InlineTextBlockV1 inline =
          (TradingFormContentV1.InlineTextBlockV1) block;
      return new InlineTextNodeV1(
          UiStyle.of().fillWidth(true),
          inline.spans(),
          textStyle(inline.role(), inline.alignment()),
          UiTextAlignment.LEFT);
    }
    if (block instanceof TradingFormContentV1.RowBlockV1) {
      TradingFormContentV1.RowBlockV1 rowBlock = (TradingFormContentV1.RowBlockV1) block;
      Row row = new Row(UiStyle.of().fillWidth(true).height(rowBlock.height()).gap(rowBlock.gap()));
      boolean groupedButtons = isGroupedButtonRow(rowBlock);
      if (groupedButtons) {
        row.setButtonGroup(true);
      }
      for (TradingFormContentV1.CellV1 cell : rowBlock.cells()) {
        UiNode child =
            createCell(
                cell,
                rowBlock.height(),
                createdActions,
                createdTextFields,
                createdSliders,
                createdTexts,
                createdFocusTargets);
        if (groupedButtons && child instanceof Button) {
          ((Button) child).setGrouped(true);
        }
        row.addChild(child);
      }
      return row;
    }
    if (block instanceof TradingFormContentV1.SpacerBlockV1) {
      return new Space(
          UiStyle.of()
              .fillWidth(true)
              .height(((TradingFormContentV1.SpacerBlockV1) block).height()));
    }
    if (block instanceof TradingFormContentV1.DividerBlockV1) {
      return new Surface(
          UiStyle.of().fillWidth(true).height(1),
          UiPaint.fill(UiTheme.defaults().colors().border()).opacity(0.52f));
    }
    if (block instanceof TradingFormContentV1.SignalBalanceBlockV1) {
      return new SignalBalanceViewV1(((TradingFormContentV1.SignalBalanceBlockV1) block).content());
    }
    throw new IllegalArgumentException("unsupported trading form block");
  }

  private UiNode createCell(
      TradingFormContentV1.CellV1 cell,
      int rowHeight,
      Map<String, Button> createdActions,
      Map<String, TradingTextFieldV1> createdTextFields,
      Map<String, TradingSliderV1> createdSliders,
      Map<String, Text> createdTexts,
      List<UiNode> createdFocusTargets) {
    UiStyle cellStyle = cellStyle(cell, rowHeight);
    switch (cell.kind()) {
      case TEXT:
        return new Text(
            cellStyle,
            cell.text(),
            textStyle(cell.role(), cell.alignment()),
            cell.colorArgb() != 0 ? cell.colorArgb() : cell.tone().argb(),
            1f);
      case BUTTON:
        TradingFormContentV1.ActionV1 action = cell.action();
        Button button =
            new Button(
                cellStyle.padding(3),
                action.label(),
                buttonTextStyle(),
                action.tone().argb(),
                action.tone().argb(),
                ignored -> {
                  action.activation().run();
                  return true;
                });
        button.setEnabled(action.enabled());
        button.setSelected(action.selected());
        UiProductionDataChainV1.bindControl(button, action.id());
        if (createdTextFields.containsKey(action.id())
            || createdSliders.containsKey(action.id())
            || createdTexts.containsKey(action.id())
            || createdActions.put(action.id(), button) != null) {
          throw new IllegalArgumentException("duplicate trading form action id: " + action.id());
        }
        createdFocusTargets.add(button);
        return button;
      case TEXT_FIELD:
        TradingFormContentV1.TextInputSpecV1 spec = cell.textInput();
        TextInputStateV1 state = new TextInputStateV1(spec.initialValue(), 64, spec.mode());
        state.blur();
        TradingTextFieldV1 field =
            spec.clipboard() == null
                ? new TradingTextFieldV1(
                    cellStyle,
                    state,
                    spec.placeholder(),
                    inputTextStyle(),
                    value -> spec.listener().changed(value),
                    value -> spec.listener().submitted(value),
                    spec.listener()::cancelled,
                    spec.enabled())
                : new TradingTextFieldV1(
                    cellStyle,
                    state,
                    spec.placeholder(),
                    inputTextStyle(),
                    spec.clipboard(),
                    value -> spec.listener().changed(value),
                    value -> spec.listener().submitted(value),
                    spec.listener()::cancelled,
                    spec.enabled());
        if (createdActions.containsKey(spec.id())
            || createdSliders.containsKey(spec.id())
            || createdTexts.containsKey(spec.id())
            || createdTextFields.put(spec.id(), field) != null) {
          throw new IllegalArgumentException("duplicate trading form text field id: " + spec.id());
        }
        UiProductionDataChainV1.bindControl(field, spec.id());
        createdFocusTargets.add(field);
        return field;
      case SLIDER:
        TradingFormContentV1.SliderSpecV1 sliderSpec = cell.slider();
        TradingSliderV1 slider =
            new TradingSliderV1(
                cellStyle,
                sliderSpec.minimum(),
                sliderSpec.maximum(),
                sliderSpec.step(),
                sliderSpec.value(),
                sliderSpec.markers(),
                sliderSpec.activeTone().argb(),
                UiTheme.defaults().colors().border(),
                UiTheme.defaults().colors().text(),
                sliderSpec.enabled(),
                sliderSpec.listener());
        if (createdActions.containsKey(sliderSpec.id())
            || createdTextFields.containsKey(sliderSpec.id())
            || createdTexts.containsKey(sliderSpec.id())
            || createdSliders.put(sliderSpec.id(), slider) != null) {
          throw new IllegalArgumentException(
              "duplicate trading form slider id: " + sliderSpec.id());
        }
        UiProductionDataChainV1.bindControl(slider, sliderSpec.id());
        createdFocusTargets.add(slider);
        return slider;
      case SPACER:
      default:
        return new Space(cellStyle);
    }
  }

  private static UiStyle cellStyle(TradingFormContentV1.CellV1 cell, int rowHeight) {
    if (cell.fixedWidth() > 0) {
      return UiStyle.of().width(cell.fixedWidth()).height(rowHeight).fillHeight(true);
    }
    return UiStyle.weight(cell.weight())
        .height(rowHeight)
        .minWidth(Math.max(1, cell.minimumWidth()))
        .fillHeight(true);
  }

  private static boolean isGroupedButtonRow(TradingFormContentV1.RowBlockV1 row) {
    int buttons = 0;
    for (TradingFormContentV1.CellV1 cell : row.cells()) {
      if (cell.kind() == TradingFormContentV1.CellKindV1.BUTTON) {
        buttons++;
      } else if (cell.kind() != TradingFormContentV1.CellKindV1.SPACER) {
        return false;
      }
    }
    return buttons >= 2;
  }

  private static UiTextStyle textStyle(
      TradingFormContentV1.TextRoleV1 role, UiTextAlignment alignment) {
    UiTextStyle base;
    switch (role) {
      case TITLE:
        base = UiTextStyle.singleLine("insignia15LTaa", 20).wrap(true, 2).ellipsize(false);
        break;
      case SECTION:
        base = UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 2).ellipsize(false);
        break;
      case VALUE:
        base = UiTextStyle.singleLine("insignia15LTaa", 22).wrap(true, 2).ellipsize(true);
        break;
      case CAPTION:
        base = UiTextStyle.singleLine("default", 13).wrap(true, 8).ellipsize(false).lineGap(1);
        break;
      case SMALL:
        base = UiTextStyle.singleLine("default", 13).wrap(true, 4).ellipsize(false).lineGap(1);
        break;
      case BODY:
      default:
        base = UiTextStyle.singleLine("default", 15).wrap(true, 24).ellipsize(false).lineGap(2);
        break;
    }
    return base.alignment(alignment);
  }

  private static UiTextStyle buttonTextStyle() {
    return UiTextStyle.singleLine("insignia15LTaa", 14)
        .alignment(UiTextAlignment.CENTER)
        .wrap(true, 2)
        .ellipsize(false);
  }

  private static UiTextStyle inputTextStyle() {
    return UiTextStyle.singleLine("default", 15).ellipsize(false);
  }
}
