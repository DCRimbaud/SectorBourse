/*
 * 职责：把自绘数值输入、提示、错误态和清零/取消/确认动作组合为共享 retained Modal 面板。
 * 输入/输出：原始文本、输入模式和回调输出固定面板树；不解析或提交业务值。
 * 不变量：唯一输入节点持有编辑状态；错误只替换提示文本和语义色；按钮与输入按稳定顺序获得焦点。
 * 边界：不读取市场、账户或存档，不创建宿主窗口或遮罩；层栈和背景由宿主 UiRoot 负责。
 * 失败语义：非正尺寸、空标签或空回调构造期拒绝；输入与按钮动作由共享节点 fail closed。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 运行时与 Java2D 示意共同消费的数值输入 Modal 面板。 */
public final class NumericInputModalV1 extends UiContainer {
  /** 一个数值输入 Modal 的不可变文案和回调。 */
  public static final class Content {
    private final String title;
    private final String initialValue;
    private final TextInputStateV1.ModeV1 inputMode;
    private final String prompt;
    private final String hint;
    private final String clearLabel;
    private final String cancelLabel;
    private final String confirmLabel;
    private final Consumer<String> changed;
    private final Consumer<String> submitted;
    private final Runnable cancelled;

    public Content(
        String title,
        String initialValue,
        TextInputStateV1.ModeV1 inputMode,
        String prompt,
        String hint,
        String clearLabel,
        String cancelLabel,
        String confirmLabel,
        Consumer<String> changed,
        Consumer<String> submitted,
        Runnable cancelled) {
      this.title = requireText(title, "title");
      this.initialValue = Objects.requireNonNull(initialValue, "initialValue");
      this.inputMode = Objects.requireNonNull(inputMode, "inputMode");
      this.prompt = requireText(prompt, "prompt");
      this.hint = Objects.requireNonNull(hint, "hint");
      this.clearLabel = requireText(clearLabel, "clearLabel");
      this.cancelLabel = requireText(cancelLabel, "cancelLabel");
      this.confirmLabel = requireText(confirmLabel, "confirmLabel");
      this.changed = Objects.requireNonNull(changed, "changed");
      this.submitted = Objects.requireNonNull(submitted, "submitted");
      this.cancelled = Objects.requireNonNull(cancelled, "cancelled");
    }
  }

  private static final int PADDING = 18;
  private static final int FIELD_Y = 50;
  private static final int FIELD_HEIGHT = 32;
  private static final int PROMPT_Y = 92;
  private static final int PROMPT_HEIGHT = 34;
  private static final int HINT_Y = 130;
  private static final int HINT_HEIGHT = 36;
  private static final int BUTTON_HEIGHT = 30;
  private static final int BUTTON_GAP = 8;
  private static final int BOTTOM_PADDING = 14;

  private final int width;
  private final int height;
  private final Text titleText;
  private final TradingTextFieldV1 input;
  private final Text promptText;
  private final Text hintText;
  private final Button clearButton;
  private final Button cancelButton;
  private final Button confirmButton;
  private final String normalPrompt;

  /** 使用空剪贴板端口创建数值输入面板。 */
  public NumericInputModalV1(int width, int height, Content content) {
    this(width, height, content, null);
  }

  /** 创建共享数值输入面板；clipboard 为 null 时禁用系统剪贴板读写。 */
  public NumericInputModalV1(
      int width, int height, Content content, TradingTextFieldV1.ClipboardPort clipboard) {
    super(UiStyle.fixed(width, height));
    if (width < 240 || height < 180) {
      throw new IllegalArgumentException("numeric input panel must be at least 240 by 180");
    }
    Content checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    this.normalPrompt = checked.prompt;
    UiProductionDataChainV1.bindField(this, "numeric_input.state");
    UiProductionDataChainV1.bindField(this, "numeric_input.value");
    UiTheme.Colors colors = UiTheme.defaults().colors();

    titleText =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.title,
            UiTextStyle.singleLine("insignia15LTaa", 20).ellipsize(true),
            colors.focus(),
            1f);
    TextInputStateV1 state = new TextInputStateV1(checked.initialValue, 24, checked.inputMode);
    TradingTextFieldV1.ClipboardPort port = clipboard == null ? new NoClipboard() : clipboard;
    input =
        new TradingTextFieldV1(
            UiStyle.of().fillWidth(true).height(FIELD_HEIGHT),
            state,
            "0",
            UiTextStyle.singleLine("insignia15LTaa", 20).ellipsize(true),
            port,
            checked.changed,
            checked.submitted,
            checked.cancelled,
            true);
    UiProductionDataChainV1.bindControl(input, "@numeric-input");
    promptText =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.prompt,
            UiTextStyle.singleLine("default", 14).wrap(true, 2).ellipsize(false).lineGap(1),
            colors.mutedText(),
            0.92f);
    hintText =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.hint,
            UiTextStyle.singleLine("default", 13).wrap(true, 2).ellipsize(false).lineGap(1),
            colors.mutedText(),
            0.78f);
    clearButton =
        new Button(
            UiStyle.of().height(BUTTON_HEIGHT).padding(4).fillWidth(true),
            checked.clearLabel,
            centeredButtonText(),
            colors.mutedText(),
            ignored -> {
              input.clearText();
              return true;
            });
    UiProductionDataChainV1.bindControl(clearButton, "@numeric-clear");
    cancelButton =
        new Button(
            UiStyle.of().height(BUTTON_HEIGHT).padding(4).fillWidth(true),
            checked.cancelLabel,
            centeredButtonText(),
            colors.text(),
            ignored -> {
              checked.cancelled.run();
              return true;
            });
    UiProductionDataChainV1.bindControl(cancelButton, "@numeric-cancel");
    confirmButton =
        new Button(
            UiStyle.of().height(BUTTON_HEIGHT).padding(4).fillWidth(true),
            checked.confirmLabel,
            centeredButtonText(),
            colors.focus(),
            colors.focus(),
            ignored -> {
              checked.submitted.accept(input.text());
              return true;
            });
    UiProductionDataChainV1.bindControl(confirmButton, "@numeric-confirm");
    addChild(titleText);
    addChild(input);
    addChild(promptText);
    addChild(hintText);
    addChild(clearButton);
    addChild(cancelButton);
    addChild(confirmButton);
  }

  /** 根据根视口计算共享面板宽度；运行时与预览共用同一预算。 */
  public static int panelWidthFor(float rootWidth) {
    float maximum = Math.max(1f, rootWidth);
    return Math.max(
        1, Math.round(Math.min(maximum, Math.min(426f, Math.max(300f, rootWidth - 48f)))));
  }

  /** 根据根视口计算共享面板高度；运行时与预览共用同一预算。 */
  public static int panelHeightFor(float rootHeight) {
    float maximum = Math.max(1f, rootHeight);
    return Math.max(
        1, Math.round(Math.min(maximum, Math.min(286f, Math.max(238f, rootHeight - 80f)))));
  }

  public String text() {
    return input.text();
  }

  /** 程序化更新输入草稿，不触发宿主变化回调。 */
  public void setText(String value) {
    input.setText(value);
  }

  /** 更新提示或错误文案；空值恢复普通提示。 */
  public void setError(String message) {
    boolean error = message != null && !message.isEmpty();
    promptText.setText(error ? message : normalPrompt);
    promptText.setColorArgb(
        error ? UiTheme.defaults().colors().critical() : UiTheme.defaults().colors().mutedText());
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
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    int originX = Math.round(assignedBounds.x());
    int originY = Math.round(assignedBounds.y());
    int contentWidth = Math.max(1, viewWidth - PADDING * 2);
    UiLayoutPass.layoutChild(
        titleText, UiRect.of(originX + PADDING, originY + 14, contentWidth, 24), context);
    UiLayoutPass.layoutChild(
        input,
        UiRect.of(originX + PADDING, originY + FIELD_Y, contentWidth, FIELD_HEIGHT),
        context);
    UiLayoutPass.layoutChild(
        promptText,
        UiRect.of(originX + PADDING, originY + PROMPT_Y, contentWidth, PROMPT_HEIGHT),
        context);
    UiLayoutPass.layoutChild(
        hintText,
        UiRect.of(originX + PADDING, originY + HINT_Y, contentWidth, HINT_HEIGHT),
        context);
    int buttonWidth = Math.max(1, (contentWidth - BUTTON_GAP * 2) / 3);
    int buttonY =
        originY + Math.max(HINT_Y + HINT_HEIGHT, viewHeight - BUTTON_HEIGHT - BOTTOM_PADDING);
    UiLayoutPass.layoutChild(
        clearButton, UiRect.of(originX + PADDING, buttonY, buttonWidth, BUTTON_HEIGHT), context);
    UiLayoutPass.layoutChild(
        cancelButton,
        UiRect.of(
            originX + PADDING + buttonWidth + BUTTON_GAP, buttonY, buttonWidth, BUTTON_HEIGHT),
        context);
    int confirmX = PADDING + (buttonWidth + BUTTON_GAP) * 2;
    UiLayoutPass.layoutChild(
        confirmButton,
        UiRect.of(
            originX + confirmX,
            buttonY,
            Math.max(1, viewWidth - PADDING - confirmX),
            BUTTON_HEIGHT),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme theme = context.theme();
    float radius = UiRoundedGlassPaintV1.modalRadius(context);
    // 弹窗底板预先混出不透明表面色；底层行情和按钮不透出，避免输入数字时背景仍在“动”。
    int modalSurface =
        TradingWorkstationPaletteV1.mixRgb(
            theme.colors().surfaceAlternate(), theme.colors().focus(), 0.024f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), modalSurface, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(
        context, bounds(), theme.colors().focus(), 0.88f, 1.25f, radius);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(bounds().x() + PADDING, bounds().y() + 42f, bounds().width() - PADDING * 2f, 1f),
        theme.colors().border(),
        0.58f,
        1f);
    super.paint(context);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The modal owns the input node and the root intentionally registers its focus.")
  public TradingTextFieldV1 input() {
    return input;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned buttons are retained nodes owned by this modal.")
  public Button clearButton() {
    return clearButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned buttons are retained nodes owned by this modal.")
  public Button cancelButton() {
    return cancelButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned buttons are retained nodes owned by this modal.")
  public Button confirmButton() {
    return confirmButton;
  }

  public List<UiNode> focusTargets() {
    List<UiNode> targets = new ArrayList<UiNode>(4);
    targets.add(input);
    targets.add(clearButton);
    targets.add(cancelButton);
    targets.add(confirmButton);
    return Collections.unmodifiableList(targets);
  }

  @Override
  protected boolean usesRootFocusRing() {
    return false;
  }

  private static UiTextStyle centeredButtonText() {
    return UiTextStyle.singleLine("insignia15LTaa", 15)
        .alignment(UiTextAlignment.CENTER)
        .wrap(true, 2)
        .ellipsize(false);
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > 240) {
      throw new IllegalArgumentException(field + " must contain 1 to 240 characters");
    }
    return checked;
  }

  private static final class NoClipboard implements TradingTextFieldV1.ClipboardPort {
    @Override
    public String readText() {
      return "";
    }

    @Override
    public void writeText(String text) {
      return;
    }
  }
}
