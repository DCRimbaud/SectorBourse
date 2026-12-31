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
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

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
  private boolean revealInitialFocusPending = true;

  public CompanyFilterPopoverV1(
      int width, int height, String title, String bindingId, List<OptionV1> options) {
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
      justification =
          "The popover owns retained option buttons and focus registration is explicit.")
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
    UiLayoutPass.layoutChild(
        titleText, UiRect.of(innerX, innerY, innerWidth, TITLE_HEIGHT), context);
    int scrollY = innerY + TITLE_HEIGHT + TITLE_GAP;
    int scrollHeight = Math.max(0, innerHeight - TITLE_HEIGHT - TITLE_GAP);
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
      return;
    }
    // ScrollView 溢出时会自行预留滚动条槽位并拥有指针捕获；浮窗不得再画第二套轨道，
    // 否则正文宽度和拖动位置会分别受两套状态驱动。
    UiLayoutPass.layoutChild(
        scrollView, UiRect.of(innerX, scrollY, innerWidth, scrollHeight), context);
    revealInitialFocusIfNeeded();
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.min(8f, Math.min(bounds().width(), bounds().height()) * 0.5f);
    // 筛选浮窗覆盖在长列表之上，底板必须 100% 不透明，否则题头与滚动行会穿透选项文字。
    int popoverSurface =
        TradingWorkstationPaletteV1.mixRgb(colors.surfaceAlternate(), colors.focus(), 0.035f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), popoverSurface, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.82f, 1.2f, radius);
    context.fillRounded(
        UiRect.of(
            bounds().x() + 8f, bounds().y() + 1.5f, Math.max(1f, bounds().width() - 16f), 1.5f),
        0.75f,
        colors.focus(),
        0.38f);
    super.paint(context);
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.WHEEL && bounds().contains(event.x(), event.y())) {
      // 标题区或 ScrollView 内部都统一换算成选项行数，防止 ±120 档位一次跨过多项。
      int rows = UiScrollbarV1.wheelRows(event.wheelDelta(), 1);
      int pixels = rows * (OPTION_HEIGHT + OPTION_GAP);
      if (pixels != 0) {
        scrollView.scrollBy(pixels);
      }
      return true;
    }
    return false;
  }

  private void revealInitialFocusIfNeeded() {
    if (!revealInitialFocusPending || !scrollable()) {
      revealInitialFocusPending = false;
      return;
    }
    UiRect viewport = scrollView.contentViewport();
    UiRect focus = initialFocus.bounds();
    if (!viewport.isPositive() || !focus.isPositive()) {
      return;
    }
    int viewportCenter = Math.round(viewport.y() + viewport.height() * 0.5f);
    int focusCenter = Math.round(focus.y() + focus.height() * 0.5f);
    // scrollY 增大时子树上移；要让已选项中心落到视口中心，必须滚动的正是 focus - viewport。
    scrollView.scrollBy(focusCenter - viewportCenter);
    revealInitialFocusPending = false;
  }

  private boolean scrollable() {
    UiRect viewport = scrollView.contentViewport();
    return viewport.isPositive() && scrollView.contentHeight() > Math.round(viewport.height());
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
