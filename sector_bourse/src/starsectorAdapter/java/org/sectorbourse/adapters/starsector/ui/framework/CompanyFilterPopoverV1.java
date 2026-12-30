/*
 * 职责：提供锚定在筛选按钮旁的滚动选项浮窗，承载势力或行业的单选结果。
 * 输入/输出：标题、选项与选择回调输出内部可滚动的 retained 面板；不读取业务状态。
 * 不变量：选项按钮实例按一次打开创建；内容超过高度时由 ScrollView 唯一滚动；关闭由宿主层栈处理。
 * 边界：不选择锚点坐标、不打开层、不绘制背景阴影，也不执行筛选判定。
 * 失败语义：非正尺寸、空选项或空标签在构造期拒绝；选项动作抛错由调用方宿主恢复边界接管。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司页势力/行业筛选的小型滚动 Popover。 */
public final class CompanyFilterPopoverV1 extends UiContainer {
  private static final int PADDING = 8;
  private static final int TITLE_HEIGHT = 22;
  private static final int TITLE_GAP = 6;
  private static final int OPTION_HEIGHT = 28;
  private static final int OPTION_GAP = 4;

  /** 一个可选择的筛选值；id 为空表示“全部/清除”。 */
  public static final class OptionV1 {
    private final String id;
    private final String label;
    private final boolean selected;
    private final Runnable activation;

    public OptionV1(String id, String label, boolean selected, Runnable activation) {
      this.id = Objects.requireNonNull(id, "id");
      this.label = requireText(label, "option label");
      this.selected = selected;
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable activation() {
      return activation;
    }
  }

  private final int width;
  private final int height;
  private final Text titleText;
  private final ScrollView scrollView;
  private final List<Button> optionButtons;
  private final Button initialFocus;

  public CompanyFilterPopoverV1(
      int width,
      int height,
      String title,
      String bindingId,
      List<OptionV1> options) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("filter popover requires positive width and height");
    }
    if (options == null || options.isEmpty()) {
      throw new IllegalArgumentException("filter popover requires at least one option");
    }
    String checkedBinding = requireText(bindingId, "bindingId");
    this.width = width;
    this.height = height;
    UiTheme theme = UiTheme.defaults();
    titleText =
        new Text(
            UiStyle.of().fillWidth(true),
            requireText(title, "title"),
            UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.LEFT),
            theme.colors().text(),
            1f);
    Column list = new Column(UiStyle.of().fillWidth(true).padding(2).gap(OPTION_GAP));
    List<Button> created = new ArrayList<Button>(options.size());
    Button selectedButton = null;
    for (OptionV1 option : options) {
      Objects.requireNonNull(option, "option");
      Button button =
          new Button(
              UiStyle.of().fillWidth(true).height(OPTION_HEIGHT).padding(4),
              option.label(),
              UiTextStyle.singleLine("insignia15LTaa", 14)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(true),
              option.selected() ? theme.colors().text() : theme.colors().mutedText(),
              ignored -> {
                option.activation().run();
                return true;
              });
      button.setGrouped(true);
      button.setSelected(option.selected());
      UiProductionDataChainV1.bindControl(button, checkedBinding);
      created.add(button);
      list.addChild(button);
      if (option.selected()) {
        selectedButton = button;
      }
    }
    optionButtons = Collections.unmodifiableList(created);
    initialFocus = selectedButton == null ? optionButtons.get(0) : selectedButton;
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).padding(2), list);
    addChild(titleText);
    addChild(scrollView);
  }

  /** 返回应首先接收键盘焦点的已选项（无已选项时为第一项）。 */
  public Button initialFocus() {
    return initialFocus;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The popover owns retained option buttons and focus registration is explicit.")
  public List<Button> optionButtons() {
    return optionButtons;
  }

  public List<UiNode> focusTargets() {
    return Collections.<UiNode>unmodifiableList(new ArrayList<UiNode>(optionButtons));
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
    int innerX = Math.round(assignedBounds.x()) + PADDING;
    int innerY = Math.round(assignedBounds.y()) + PADDING;
    int innerWidth = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    int innerHeight = Math.max(1, Math.round(assignedBounds.height()) - PADDING * 2);
    UiLayoutPass.layoutChild(titleText, UiRect.of(innerX, innerY, innerWidth, TITLE_HEIGHT), context);
    int scrollY = innerY + TITLE_HEIGHT + TITLE_GAP;
    int scrollHeight = Math.max(0, innerHeight - TITLE_HEIGHT - TITLE_GAP);
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
      return;
    }
    UiLayoutPass.layoutChild(
        scrollView, UiRect.of(innerX, scrollY, innerWidth, scrollHeight), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.min(8f, Math.min(bounds().width(), bounds().height()) * 0.5f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.surfaceAlternate(), 0.985f, radius);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.focus(), 0.035f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.82f, 1.2f, radius);
    context.fillRounded(
        UiRect.of(
            bounds().x() + 8f,
            bounds().y() + 1.5f,
            Math.max(1f, bounds().width() - 16f),
            1.5f),
        0.75f,
        0xffffffff,
        0.32f);
    super.paint(context);
    paintScrollbar(context);
  }

  private void paintScrollbar(UiRenderContext context) {
    UiRect viewport = scrollView.contentViewport();
    int contentHeight = scrollView.contentHeight();
    int viewportHeight = Math.max(1, Math.round(viewport.height()));
    if (!viewport.isPositive() || contentHeight <= viewportHeight) {
      return;
    }
    float trackHeight = Math.max(1f, viewport.height() - 4f);
    float ratio = Math.max(0.12f, viewportHeight / (float) contentHeight);
    float thumbHeight = Math.max(18f, Math.min(trackHeight, trackHeight * ratio));
    int maximumScroll = Math.max(1, contentHeight - viewportHeight);
    float offset =
        Math.max(0f, Math.min(1f, scrollView.scrollY() / (float) maximumScroll));
    float trackX = viewport.right() - 4f;
    float trackY = viewport.y() + 2f;
    context.fillRounded(
        UiRect.of(trackX, trackY, 3f, trackHeight),
        1.5f,
        context.theme().colors().border(),
        0.34f);
    context.fillRounded(
        UiRect.of(trackX, trackY + (trackHeight - thumbHeight) * offset, 3f, thumbHeight),
        1.5f,
        context.theme().colors().mutedText(),
        0.72f);
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
