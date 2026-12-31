/*
 * 职责：提供一或两个文本框的小型战役主线程数值输入对话框。
 * 输入/输出：玩家确认的原始文本交给调用方；对话框自身不解析经济值、不提交命令。
 * 输入/线程：自绘输入插件直接处理鼠标、键盘、选区、粘贴、焦点恢复和取消。
 * 失败语义：处理器拒绝非法值时对话框保持打开；关闭后回调由宿主恢复父可视界面。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.CustomVisualDialogDelegate;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.awt.Color;
import java.util.List;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/**
 * 仅含一或两个聚焦文本框的小型战役主线程数值输入对话框。
 *
 * <p>对话框不持有经济状态，只把玩家输入的原始文本返回调用方；调用方必须通过核心契约解析和校验后，才能提交命令。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "The game owns the live PositionAPI lifecycle; copying it would break rendering.")
public final class PlayerNumericInputDialog
    implements CustomVisualDialogDelegate, CustomUIPanelPlugin {
  private static final Logger LOG = Logger.getLogger(PlayerNumericInputDialog.class);

  /** 仅在玩家点击本地化确认按钮后接收文本。 */
  public interface ConfirmHandler {
    /** 处理确认后的文本；抛出参数异常时对话框保持打开。 */
    void confirmed(String value) throws IllegalArgumentException;
  }

  /** 接收数量与价格票据对话框中的两组原始文本。 */
  public interface TwoValueConfirmHandler {
    /** 处理两组确认文本；任一值非法时抛出参数异常。 */
    void confirmed(String first, String second) throws IllegalArgumentException;
  }

  private static final float PADDING = 12f;
  private static final float LABEL_PADDING = 6f;

  private final float width;
  private final float height;
  private final String title;
  private final String prompt;
  private final String secondPrompt;
  private final String confirmText;
  private final String cancelText;
  private final String invalidText;
  private final ConfirmHandler confirmHandler;
  private final TwoValueConfirmHandler twoValueConfirmHandler;

  private CustomPanelAPI root;
  private CustomPanelAPI content;
  private DialogCallbacks callbacks;
  private TextInputStateV1 inputState;
  private TextInputStateV1 secondInputState;
  private TextInputFieldPluginV1 inputPlugin;
  private TextInputFieldPluginV1 secondInputPlugin;
  private String currentValue;
  private String currentSecondValue;
  private String error;
  private Runnable onDismissed;
  private boolean dismissalNotified;
  private PositionAPI position;

  /** 创建单字段数值输入对话框，并校验尺寸、处理器和本地化文本。 */
  public PlayerNumericInputDialog(
      float width,
      float height,
      String title,
      String prompt,
      String initialValue,
      String confirmText,
      String cancelText,
      String invalidText,
      ConfirmHandler confirmHandler) {
    this(
        width,
        height,
        title,
        prompt,
        initialValue,
        null,
        null,
        confirmText,
        cancelText,
        invalidText,
        confirmHandler,
        null);
  }

  /** 创建双字段数量与价格输入对话框，并校验尺寸、处理器和本地化文本。 */
  public PlayerNumericInputDialog(
      float width,
      float height,
      String title,
      String firstPrompt,
      String firstInitialValue,
      String secondPrompt,
      String secondInitialValue,
      String confirmText,
      String cancelText,
      String invalidText,
      TwoValueConfirmHandler confirmHandler) {
    this(
        width,
        height,
        title,
        firstPrompt,
        firstInitialValue,
        secondPrompt,
        secondInitialValue,
        confirmText,
        cancelText,
        invalidText,
        null,
        confirmHandler);
  }

  private PlayerNumericInputDialog(
      float width,
      float height,
      String title,
      String prompt,
      String initialValue,
      String secondPrompt,
      String secondInitialValue,
      String confirmText,
      String cancelText,
      String invalidText,
      ConfirmHandler confirmHandler,
      TwoValueConfirmHandler twoValueConfirmHandler) {
    if (width < 240f || height < 180f) {
      throw new IllegalArgumentException("numeric dialog must be at least 240 by 180 UI units");
    }
    this.width = width;
    this.height = height;
    this.title = Objects.requireNonNull(title, "title");
    this.prompt = Objects.requireNonNull(prompt, "prompt");
    this.secondPrompt = secondPrompt;
    this.confirmText = Objects.requireNonNull(confirmText, "confirmText");
    this.cancelText = Objects.requireNonNull(cancelText, "cancelText");
    this.invalidText = Objects.requireNonNull(invalidText, "invalidText");
    if ((confirmHandler == null) == (twoValueConfirmHandler == null)) {
      throw new IllegalArgumentException("exactly one confirm handler is required");
    }
    if ((secondPrompt == null) != (secondInitialValue == null)) {
      throw new IllegalArgumentException("second field prompt and initial value must agree");
    }
    this.confirmHandler = confirmHandler;
    this.twoValueConfirmHandler = twoValueConfirmHandler;
    this.currentValue = Objects.requireNonNull(initialValue, "initialValue");
    this.currentSecondValue = secondInitialValue;
  }

  @Override
  public void init(CustomPanelAPI customPanel, DialogCallbacks dialogCallbacks) {
    this.root = Objects.requireNonNull(customPanel, "customPanel");
    this.callbacks = Objects.requireNonNull(dialogCallbacks, "dialogCallbacks");
    dismissalNotified = false;
    StarsectorVisualDialogTransparencyV1.configureCustomVisual(root);
    build();
  }

  @Override
  public CustomUIPanelPlugin getCustomPanelPlugin() {
    return this;
  }

  /** 安装关闭后回调，用于恢复父可视界面。 */
  void setOnDismissed(Runnable callback) {
    this.onDismissed = callback;
  }

  @Override
  public float getNoiseAlpha() {
    return 0f;
  }

  @Override
  public void advance(float amount) {
    // 对话框由事件驱动，键盘输入由当前聚焦文本框处理。
  }

  @Override
  public void reportDismissed(int option) {
    notifyDismissed();
  }

  @Override
  public void positionChanged(PositionAPI position) {
    this.position = position;
  }

  @Override
  public void renderBelow(float alphaMult) {
    if (position == null) {
      return;
    }
    float alpha = Math.max(0f, Math.min(1f, alphaMult));
    drawPanelSurface(alpha);
  }

  @Override
  public void render(float alphaMult) {
    if (position == null) {
      return;
    }
    float alpha = Math.max(0f, Math.min(1f, alphaMult));
    drawPanelFrame(alpha);
  }

  @Override
  public void processInput(List<InputEventAPI> events) {
    if (events == null || events.isEmpty()) {
      return;
    }
    try {
      for (InputEventAPI event : events) {
        if (event == null || event.isConsumed()) {
          continue;
        }
        if (secondInputPlugin != null && secondInputPlugin.contains(event) && inputPlugin != null) {
          inputPlugin.blur();
        } else if (inputPlugin != null
            && inputPlugin.contains(event)
            && secondInputPlugin != null) {
          secondInputPlugin.blur();
        }
        if (inputPlugin != null && inputPlugin.handleInputEvent(event)) {
          event.consume();
          continue;
        }
        if (secondInputPlugin != null && secondInputPlugin.handleInputEvent(event)) {
          event.consume();
        }
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI] numeric-dialog input failed closed", failure);
      error = invalidText;
      buildAfterFailure();
    }
  }

  private void drawPanelSurface(float alphaMult) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Color surface = withAlpha(new Color(colors.surface(), true), 0.86f);
    Color surfaceAlt = withAlpha(new Color(colors.surfaceAlternate(), true), 0.90f);
    float widthValue = position.getWidth();
    float heightValue = position.getHeight();
    float left = position.getX();
    float top = position.getY() + heightValue;
    float right = left + widthValue;
    float bottom = top - heightValue;
    float cut = Math.min(9f, Math.min(widthValue, heightValue) * 0.10f);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LIGHTING_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glShadeModel(GL11.GL_SMOOTH);
      GL11.glBegin(GL11.GL_TRIANGLE_FAN);
      setPanelVertex(
          (left + right) * 0.5f,
          (top + bottom) * 0.5f,
          top,
          bottom,
          alphaMult,
          surface,
          surfaceAlt);
      setPanelVertex(left + cut, top, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(right - cut, top, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(right, top - cut, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(right, bottom + cut, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(right - cut, bottom, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(left + cut, bottom, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(left, bottom + cut, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(left, top - cut, top, bottom, alphaMult, surface, surfaceAlt);
      setPanelVertex(left + cut, top, top, bottom, alphaMult, surface, surfaceAlt);
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  private static void setPanelVertex(
      float x, float y, float top, float bottom, float alphaMult, Color surface, Color surfaceAlt) {
    float ratio = Math.max(0f, Math.min(1f, (top - y) / Math.max(1f, top - bottom)));
    float alpha = alphaMult * (surfaceAlt.getAlpha() / 255f) * (0.94f - ratio * 0.12f);
    Color color = ratio < 0.5f ? surfaceAlt : surface;
    GL11.glColor4f(
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        Math.max(0f, Math.min(1f, alpha)));
    GL11.glVertex2f(x, y);
  }

  private void drawPanelFrame(float alphaMult) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Color border = withAlpha(new Color(colors.border(), true), 0.88f);
    Color accent = withAlpha(new Color(colors.focus(), true), 0.78f);
    float widthValue = position.getWidth();
    float heightValue = position.getHeight();
    float left = position.getX();
    float top = position.getY() + heightValue;
    float right = left + widthValue;
    float bottom = top - heightValue;
    float cut = Math.min(9f, Math.min(widthValue, heightValue) * 0.10f);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(1f);
      GL11.glBegin(GL11.GL_LINES);
      setLineColor(border, alphaMult);
      GL11.glVertex2f(left + cut, top);
      GL11.glVertex2f(right - cut, top);
      GL11.glVertex2f(right, top - cut);
      GL11.glVertex2f(right, bottom + cut);
      GL11.glVertex2f(right - cut, bottom);
      GL11.glVertex2f(left + cut, bottom);
      GL11.glVertex2f(left, bottom + cut);
      GL11.glVertex2f(left, top - cut);
      setLineColor(accent, alphaMult);
      GL11.glVertex2f(left + 7f + cut, top - 5f);
      GL11.glVertex2f(right - 7f - cut, top - 5f);
      GL11.glVertex2f(right - 5f, top - 7f - cut);
      GL11.glVertex2f(right - 5f, bottom + 7f + cut);
      GL11.glVertex2f(right - 7f - cut, bottom + 5f);
      GL11.glVertex2f(left + 7f + cut, bottom + 5f);
      GL11.glVertex2f(left + 5f, bottom + 7f + cut);
      GL11.glVertex2f(left + 5f, top - 7f - cut);
      for (int node = 0; node < 4; node++) {
        float y = bottom + 22f + node * Math.max(24f, (heightValue - 44f) / 3f);
        float radius = node == 1 ? 3.8f : 2.8f;
        setLineColor(node % 2 == 0 ? accent : border, alphaMult * 0.86f);
        GL11.glVertex2f(left + 7f, y + radius);
        GL11.glVertex2f(left + 7f + radius, y);
        GL11.glVertex2f(left + 7f + radius, y);
        GL11.glVertex2f(left + 7f, y - radius);
        GL11.glVertex2f(left + 7f, y - radius);
        GL11.glVertex2f(left + 7f - radius, y);
        GL11.glVertex2f(left + 7f - radius, y);
        GL11.glVertex2f(left + 7f, y + radius);
      }
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  private static void setLineColor(Color color, float alpha) {
    GL11.glColor4f(
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        Math.max(0f, Math.min(1f, alpha)));
  }

  @Override
  public void buttonPressed(Object buttonId) {
    LOG.info("[SXB][UI] numeric-dialog click action=" + buttonId);
    try {
      if ("confirm".equals(buttonId)) {
        confirm();
        return;
      }
      if ("cancel".equals(buttonId)) {
        cancel();
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI] numeric-dialog button failed closed", failure);
      error = invalidText;
      buildAfterFailure();
    }
  }

  private void confirm() {
    String value = inputState == null ? currentValue : inputState.text();
    currentValue = value == null ? "" : value;
    try {
      if (twoValueConfirmHandler == null) {
        confirmHandler.confirmed(currentValue);
      } else {
        String secondValue =
            secondInputState == null ? currentSecondValue : secondInputState.text();
        currentSecondValue = secondValue == null ? "" : secondValue;
        twoValueConfirmHandler.confirmed(currentValue, currentSecondValue);
      }
      LOG.info("[SXB][UI] numeric-dialog confirm result=accepted");
      callbacks.dismissDialog();
      notifyDismissed();
    } catch (IllegalArgumentException failure) {
      LOG.info("[SXB][UI] numeric-dialog confirm result=rejected");
      error = invalidText;
      buildAfterFailure();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI] numeric-dialog confirm failed closed", failure);
      error = invalidText;
      buildAfterFailure();
    }
  }

  private void buildAfterFailure() {
    try {
      build();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI] numeric-dialog recovery rebuild failed", failure);
    }
  }

  private void cancel() {
    callbacks.dismissDialog();
    notifyDismissed();
  }

  private void notifyDismissed() {
    if (dismissalNotified) {
      return;
    }
    dismissalNotified = true;
    Runnable callback = onDismissed;
    onDismissed = null;
    inputState = null;
    secondInputState = null;
    inputPlugin = null;
    secondInputPlugin = null;
    content = null;
    root = null;
    position = null;
    if (callback != null) {
      try {
        callback.run();
      } catch (RuntimeException | LinkageError failure) {
        LOG.warn("[SXB][UI] numeric-dialog dismissal callback failed", failure);
      }
    }
  }

  private void build() {
    if (content != null) {
      root.removeComponent(content);
    }
    content = root.createCustomPanel(width, height, this);
    content.setOpacity(1f);
    root.addComponent(content).inTL(0f, 0f);

    // 弹窗不再持有固定深色色板：每次构建/失败重建都从当前活动主题取表面，再对每个
    // 实际文字表面计算对比度。浅色模式得到白底深字，深色模式得到炭黑底浅字，错误色
    // 和按钮文字也不会沿用在另一主题下失效的硬编码颜色。
    UiTheme.Colors themeColors = UiTheme.defaults().colors();
    int dialogSurfaceRgb = themeColors.surface();
    int fieldRgb =
        TradingWorkstationPaletteV1.mixRgb(themeColors.surface(), themeColors.rail(), 0.35f);
    int dialogTextRgb = themeColors.readableText(themeColors.text(), dialogSurfaceRgb);
    int dialogMutedRgb = themeColors.readableText(themeColors.mutedText(), dialogSurfaceRgb);
    int fieldTextRgb = themeColors.readableText(themeColors.text(), fieldRgb);
    int fieldMutedRgb = themeColors.readableText(themeColors.mutedText(), fieldRgb);
    int errorRgb = themeColors.readableText(themeColors.critical(), dialogSurfaceRgb);
    int confirmTextRgb = themeColors.readableText(themeColors.focus(), fieldRgb);
    int cancelTextRgb = themeColors.readableText(themeColors.text(), fieldRgb);
    Color dialogText = new Color(dialogTextRgb, true);
    Color dialogMuted = new Color(dialogMutedRgb, true);
    Color field = withAlpha(new Color(fieldRgb, true), 0.95f);
    Color border = new Color(themeColors.border(), true);
    Color accent = new Color(themeColors.focus(), true);
    TooltipMakerAPI ui =
        content.createUIElement(width - PADDING * 2f, height - PADDING * 2f, false);
    ui.setBgAlpha(0f);
    ui.setForceProcessInput(true);
    ui.setActionListenerDelegate((data, source) -> buttonPressed(data));
    ui.setParaFontDefault();
    ui.setParaFontColor(dialogText);
    ui.addTitle(title, dialogText);
    ui.addPara(prompt, dialogMuted, LABEL_PADDING);
    if (error != null) {
      ui.addPara(error, new Color(errorRgb, true), LABEL_PADDING);
    }

    inputState = new TextInputStateV1(currentValue, 24, TextInputStateV1.ModeV1.TEXT);
    inputPlugin =
        createTextField(
            content,
            PADDING + ui.getHeightSoFar() + 2f,
            inputState,
            () -> currentValue = inputState.text(),
            this::confirm,
            new Color(fieldTextRgb, true),
            new Color(fieldMutedRgb, true),
            field,
            border,
            accent,
            withAlpha(accent, 0.42f));
    ui.addSpacer(36f);

    if (secondPrompt != null) {
      ui.addPara(secondPrompt, dialogMuted, LABEL_PADDING);
      secondInputState = new TextInputStateV1(currentSecondValue, 24, TextInputStateV1.ModeV1.TEXT);
      secondInputPlugin =
          createTextField(
              content,
              PADDING + ui.getHeightSoFar() + 2f,
              secondInputState,
              () -> currentSecondValue = secondInputState.text(),
              this::confirm,
              new Color(fieldTextRgb, true),
              new Color(fieldMutedRgb, true),
              field,
              border,
              accent,
              withAlpha(accent, 0.42f));
      secondInputPlugin.blur();
      ui.addSpacer(36f);
    }
    ui.addSpacer(10f);

    float buttonWidth = (width - PADDING * 5f) / 2f;
    ButtonAPI confirm =
        ui.addButton(
            confirmText,
            "confirm",
            new Color(confirmTextRgb, true),
            field,
            Alignment.MID,
            CutStyle.NONE,
            buttonWidth,
            28f,
            8f);
    ButtonAPI cancel =
        ui.addButton(
            cancelText,
            "cancel",
            new Color(cancelTextRgb, true),
            field,
            Alignment.MID,
            CutStyle.NONE,
            buttonWidth,
            28f,
            8f);
    confirm.setEnabled(true);
    cancel.setEnabled(true);
    content.addUIElement(ui).inTL(PADDING, PADDING);
    inputPlugin.focus();
  }

  private TextInputFieldPluginV1 createTextField(
      CustomPanelAPI parent,
      float y,
      TextInputStateV1 state,
      Runnable changed,
      Runnable submitted,
      Color textColor,
      Color mutedColor,
      Color fieldColor,
      Color borderColor,
      Color accentColor,
      Color prefixColor) {
    TextInputFieldPluginV1 plugin =
        new TextInputFieldPluginV1(
            state,
            () -> "",
            textColor,
            mutedColor,
            fieldColor,
            borderColor,
            accentColor,
            prefixColor,
            changed,
            submitted,
            this::cancel);
    float fieldWidth = width - PADDING * 4f;
    CustomPanelAPI field = parent.createCustomPanel(fieldWidth, 30f, plugin);
    parent.addComponent(field).inTL(PADDING, y);
    TooltipMakerAPI measure = field.createUIElement(Math.max(40f, fieldWidth - 16f), 22f, false);
    measure.setBgAlpha(0f);
    measure.setParaFontDefault();
    measure.setParaFontColor(textColor);
    LabelAPI label = measure.addPara(state.text(), textColor, 0f);
    label.autoSizeToWidth(Math.max(1f, fieldWidth - 16f));
    field.addUIElement(measure).inTL(8f, 4f);
    plugin.bind(measure, label);
    return plugin;
  }

  private static Color withAlpha(Color color, float alpha) {
    return new Color(
        color.getRed(),
        color.getGreen(),
        color.getBlue(),
        Math.max(0, Math.min(255, Math.round(alpha * 255f))));
  }
}
