/*
 * 职责：绘制账户底部活动卡，提供三页签、固定条数上限说明以及账本/成交/风险事件的独立滚动正文。
 * 数据流：只消费 AccountDashboardContentV1.ActivityV1，不读取账本或风险业务，也不重新推导颜色与比例。
 * 不变量：页签始终三个且只选中一个；滚动区只有一个 owner；右上角上限说明不可点击、不进入焦点链；风险时间线、成交与账本共享页签动作契约。
 * 失败语义：空集合显示内容提供的本地化空态；非法索引由 Tabs 构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户动态卡的 retained 实现。 */
final class AccountActivityPanelViewV1 extends UiContainer {
  private static final int TAB_HEIGHT = 28;
  private static final float LIMIT_MIN_WIDTH = 88f;
  private static final float LIMIT_MAX_WIDTH = 112f;
  private static final int LIMIT_HEIGHT = 24;
  private final Tabs tabs;
  private final AccountDashboardUiSupportV1.PreparedText feedLimitLabel;
  private final ScrollView scrollView;
  private final AccountDashboardUiSupportV1.PreparedText title;
  private final List<UiNode> focusTargets;

  AccountActivityPanelViewV1(AccountDashboardContentV1.ActivityV1 content) {
    super(UiStyle.of().fillWidth(true).fillHeight(true));
    Objects.requireNonNull(content, "activity content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    title = AccountDashboardUiSupportV1.left(content.title(), "insignia15LTaa", 20);
    List<String> labels = new ArrayList<String>(content.tabs().size());
    int selectedIndex = 0;
    for (int index = 0; index < content.tabs().size(); index++) {
      AccountDashboardContentV1.ActivityTabV1 tab = content.tabs().get(index);
      labels.add(tab.label());
      if (tab.selected()) {
        selectedIndex = index;
      }
    }
    tabs =
        new Tabs(
            UiStyle.of().height(TAB_HEIGHT).padding(2),
            labels,
            UiTextStyle.singleLine("insignia15LTaa", 13)
                .alignment(UiTextAlignment.CENTER)
                .ellipsize(true),
            colors.text(),
            colors.mutedText(),
            selectedIndex,
            index -> content.tabs().get(index).activation().run());
    UiProductionDataChainV1.bindControl(tabs, "@account-activity-tab");
    // 上限说明只是静态元数据：用 PreparedText 直接绘制，不创建 Button、不注册数据链动作，
    // 也不加入焦点目标。防复发：不得把“最近 N 条”做成看似可点击却无行为的假按钮。
    feedLimitLabel = AccountDashboardUiSupportV1.right(content.feedLimitLabel(), "default", 12);
    UiNode body = activityBody(content);
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(3), body);
    addChild(tabs);
    addChild(scrollView);
    List<UiNode> targets = new ArrayList<UiNode>(2);
    targets.add(tabs);
    targets.add(scrollView);
    focusTargets = Collections.unmodifiableList(targets);
  }

  List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, 600, 190);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x());
    int y = Math.round(assignedBounds.y());
    int width = Math.max(1, Math.round(assignedBounds.width()));
    int height = Math.max(1, Math.round(assignedBounds.height()));
    int titleWidth = Math.min(112, Math.max(70, width / 8));
    title.layout(titleWidth, context);
    // 标题从卡片左内边距 16px 开始，页签起点必须同时避开这 16px 与标题自身宽度，
    // 否则两者会占用同一段绘制矩形，长标题下直接视觉重叠。
    int tabsX = x + 16 + Math.max(0, titleWidth) + 10;
    int limitWidth = feedLimitWidth(width);
    int limitX = x + width - 12 - limitWidth;
    // 按上限说明的真实右边界计算页签宽度，而不保留旧“58px 按钮 + 78px 预留”的魔数；
    // 这样中英文上限文案变长时页签会收缩，不会与右侧说明互相覆盖。
    int availableForTabs = Math.max(1, limitX - 8 - tabsX);
    int tabsWidth = Math.min(330, availableForTabs);
    UiLayoutPass.layoutChild(tabs, UiRect.of(tabsX, y + 8, tabsWidth, TAB_HEIGHT), context);
    feedLimitLabel.layout(limitWidth, context);
    UiLayoutPass.layoutChild(
        scrollView,
        UiRect.of(x + 10, y + 48, Math.max(1, width - 20), Math.max(1, height - 54)),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (bounds().isPositive()) {
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), 12f, false);
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.hairline(
          context, bounds().x() + 10f, bounds().y() + 42f, bounds().right() - 10f, false);
      title.draw(
          context,
          bounds().x() + 16f,
          bounds().y() + 8f,
          Math.min(112f, Math.max(70f, bounds().width() / 8f)),
          28f,
          colors.text(),
          1f);
      int limitWidth = feedLimitWidth(Math.max(1, Math.round(bounds().width())));
      feedLimitLabel.draw(
          context,
          bounds().right() - 12f - limitWidth,
          bounds().y() + 10f,
          limitWidth,
          LIMIT_HEIGHT,
          colors.mutedText(),
          1f);
    }
    super.paint(context);
  }

  /** 在窄卡片保留可读下限、在宽卡片按比例扩张，但始终给页签留出空间。 */
  private static int feedLimitWidth(int panelWidth) {
    return Math.round(
        AccountDashboardUiSupportV1.clamp(panelWidth * 0.16f, LIMIT_MIN_WIDTH, LIMIT_MAX_WIDTH));
  }

  private static UiNode activityBody(AccountDashboardContentV1.ActivityV1 content) {
    switch (content.selectedKind()) {
      case LEDGER:
        return new LedgerActivityNode(content);
      case FILLS:
        return new FillsActivityNode(content);
      case RISK:
        return new RiskActivityNode(content);
      default:
        throw new IllegalArgumentException(
            "unsupported account activity kind: " + content.selectedKind());
    }
  }

  private abstract static class ActivityBodyNode extends UiNode {
    private final int desiredHeight;

    ActivityBodyNode(int desiredHeight) {
      super(UiStyle.of().fillWidth(true));
      this.desiredHeight = Math.max(1, desiredHeight);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 600, desiredHeight);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    void drawEmpty(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.PreparedText message =
          AccountDashboardUiSupportV1.center(emptyMessage(), "default", 14);
      message.layout(Math.max(1, Math.round(bounds().width()) - 20), context);
      message.draw(
          context,
          bounds().x() + 10f,
          bounds().y() + 8f,
          Math.max(1f, bounds().width() - 20f),
          26f,
          colors.mutedText(),
          1f);
    }

    abstract String emptyMessage();
  }

  private static final class LedgerActivityNode extends ActivityBodyNode {
    private static final float[] FRACTIONS = {0.15f, 0.11f, 0.43f, 0.16f, 0.15f};
    private static final int HEADER_HEIGHT = 24;
    private static final int ROW_HEIGHT = 32;
    private final List<AccountDashboardContentV1.LedgerRowV1> rows;
    private final String emptyMessage;
    private final AccountDashboardUiSupportV1.PreparedText[] headers =
        new AccountDashboardUiSupportV1.PreparedText[5];
    private final List<AccountDashboardUiSupportV1.PreparedText[]> cells =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText[]>();

    LedgerActivityNode(AccountDashboardContentV1.ActivityV1 content) {
      super(HEADER_HEIGHT + Math.max(1, content.ledgerRows().size()) * ROW_HEIGHT + 4);
      rows = content.ledgerRows();
      emptyMessage = content.emptyMessage();
      for (int column = 0; column < 5; column++) {
        headers[column] =
            column == 3 || column == 4
                ? AccountDashboardUiSupportV1.right(
                    content.ledgerHeaders().get(column), "default", 12)
                : AccountDashboardUiSupportV1.left(
                    content.ledgerHeaders().get(column), "default", 12);
      }
      for (AccountDashboardContentV1.LedgerRowV1 row : rows) {
        cells.add(
            new AccountDashboardUiSupportV1.PreparedText[] {
              AccountDashboardUiSupportV1.left(row.time(), "default", 13),
              AccountDashboardUiSupportV1.center(row.typeLabel(), "default", 13),
              AccountDashboardUiSupportV1.left(row.description(), "default", 13),
              AccountDashboardUiSupportV1.right(row.cashImpact(), "insignia15LTaa", 13),
              AccountDashboardUiSupportV1.right(row.status(), "default", 13)
            });
      }
    }

    @Override
    String emptyMessage() {
      return emptyMessage;
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      for (int column = 0; column < 5; column++) {
        int columnWidth = Math.max(1, Math.round(width * FRACTIONS[column]) - 8);
        headers[column].layout(columnWidth, context);
      }
      for (AccountDashboardUiSupportV1.PreparedText[] row : cells) {
        for (int column = 0; column < 5; column++) {
          int columnWidth =
              Math.max(1, Math.round(width * FRACTIONS[column]) - (column == 1 ? 14 : 8));
          row[column].layout(columnWidth, context);
        }
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      if (rows.isEmpty()) {
        drawEmpty(context);
        return;
      }
      float cursor = bounds().x();
      for (int column = 0; column < 5; column++) {
        float columnWidth = bounds().width() * FRACTIONS[column];
        headers[column].draw(
            context,
            cursor,
            bounds().y() + 1f,
            Math.max(1f, columnWidth - 8f),
            22f,
            colors.mutedText(),
            1f);
        cursor += columnWidth;
      }
      for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
        float rowY = bounds().y() + HEADER_HEIGHT + rowIndex * ROW_HEIGHT;
        AccountDashboardUiSupportV1.hairline(context, bounds().x(), rowY, bounds().right(), false);
        AccountDashboardContentV1.LedgerRowV1 row = rows.get(rowIndex);
        AccountDashboardUiSupportV1.PreparedText[] rowCells = cells.get(rowIndex);
        cursor = bounds().x();
        for (int column = 0; column < 5; column++) {
          float columnWidth = bounds().width() * FRACTIONS[column];
          if (column == 1) {
            float chipWidth = Math.max(40f, columnWidth - 14f);
            UiRect chip = UiRect.of(cursor, rowY + 6f, chipWidth, 20f);
            AccountDashboardUiSupportV1.paintSoftChip(context, chip, row.typeTone(), 7f);
            int inset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
            rowCells[column].draw(
                context,
                chip.x() + inset,
                chip.y(),
                Math.max(1f, chip.width() - inset * 2f),
                chip.height(),
                AccountDashboardUiSupportV1.softChipText(colors, row.typeTone()),
                1f);
          } else {
            int color =
                column == 3
                    ? row.cashTone().argb(colors)
                    : column == 4 ? colors.mutedText() : colors.text();
            rowCells[column].draw(
                context, cursor, rowY, Math.max(1f, columnWidth - 8f), ROW_HEIGHT, color, 1f);
          }
          cursor += columnWidth;
        }
      }
    }
  }

  private static final class FillsActivityNode extends ActivityBodyNode {
    private static final float[] FRACTIONS = {0.12f, 0.09f, 0.31f, 0.12f, 0.13f, 0.23f};
    private static final int CAPTION_HEIGHT = 22;
    private static final int HEADER_HEIGHT = 24;
    private static final int ROW_HEIGHT = 32;
    private final AccountDashboardContentV1.ActivityV1 content;
    private final AccountDashboardUiSupportV1.PreparedText captionLeft;
    private final AccountDashboardUiSupportV1.PreparedText captionRight;
    private final AccountDashboardUiSupportV1.PreparedText[] headers =
        new AccountDashboardUiSupportV1.PreparedText[6];
    private final List<AccountDashboardUiSupportV1.PreparedText[]> cells =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText[]>();

    FillsActivityNode(AccountDashboardContentV1.ActivityV1 content) {
      super(
          CAPTION_HEIGHT + HEADER_HEIGHT + Math.max(1, content.fillRows().size()) * ROW_HEIGHT + 4);
      this.content = content;
      captionLeft = AccountDashboardUiSupportV1.left(content.fillCaption(), "default", 12);
      captionRight = AccountDashboardUiSupportV1.right(content.countCaption(), "default", 12);
      for (int column = 0; column < 6; column++) {
        headers[column] =
            column < 2
                ? AccountDashboardUiSupportV1.left(content.fillHeaders().get(column), "default", 12)
                : AccountDashboardUiSupportV1.right(
                    content.fillHeaders().get(column), "default", 12);
      }
      for (AccountDashboardContentV1.FillRowV1 row : content.fillRows()) {
        cells.add(
            new AccountDashboardUiSupportV1.PreparedText[] {
              AccountDashboardUiSupportV1.left(row.time(), "default", 13),
              AccountDashboardUiSupportV1.center(row.sideLabel(), "default", 13),
              AccountDashboardUiSupportV1.left(row.companyName(), "default", 13),
              AccountDashboardUiSupportV1.right(row.quantity(), "default", 13),
              AccountDashboardUiSupportV1.right(row.price(), "default", 13),
              AccountDashboardUiSupportV1.right(row.realizedPnl(), "insignia15LTaa", 13)
            });
      }
    }

    @Override
    String emptyMessage() {
      return content.emptyMessage();
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      captionLeft.layout(Math.max(1, width - 120), context);
      captionRight.layout(110, context);
      for (int column = 0; column < 6; column++) {
        headers[column].layout(Math.max(1, Math.round(width * FRACTIONS[column]) - 8), context);
      }
      for (AccountDashboardUiSupportV1.PreparedText[] row : cells) {
        for (int column = 0; column < 6; column++) {
          row[column].layout(
              Math.max(1, Math.round(width * FRACTIONS[column]) - (column == 1 ? 14 : 8)), context);
        }
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      captionLeft.draw(
          context,
          bounds().x(),
          bounds().y(),
          Math.max(1f, bounds().width() - 120f),
          CAPTION_HEIGHT,
          colors.mutedText(),
          1f);
      captionRight.draw(
          context,
          bounds().right() - 110f,
          bounds().y(),
          110f,
          CAPTION_HEIGHT,
          colors.mutedText(),
          1f);
      if (content.fillRows().isEmpty()) {
        UiRect emptyBounds =
            UiRect.of(bounds().x(), bounds().y() + CAPTION_HEIGHT, bounds().width(), 48f);
        UiNode fake = this;
        if (fake.bounds().isPositive()) {
          AccountDashboardUiSupportV1.PreparedText empty =
              AccountDashboardUiSupportV1.center(content.emptyMessage(), "default", 14);
          empty.layout(Math.max(1, Math.round(emptyBounds.width()) - 20), context);
          empty.draw(
              context,
              emptyBounds.x() + 10f,
              emptyBounds.y(),
              Math.max(1f, emptyBounds.width() - 20f),
              emptyBounds.height(),
              colors.mutedText(),
              1f);
        }
        return;
      }
      float headerY = bounds().y() + CAPTION_HEIGHT;
      float cursor = bounds().x();
      for (int column = 0; column < 6; column++) {
        float columnWidth = bounds().width() * FRACTIONS[column];
        headers[column].draw(
            context,
            cursor,
            headerY,
            Math.max(1f, columnWidth - 8f),
            HEADER_HEIGHT,
            colors.mutedText(),
            1f);
        cursor += columnWidth;
      }
      float rowsTop = headerY + HEADER_HEIGHT;
      for (int rowIndex = 0; rowIndex < content.fillRows().size(); rowIndex++) {
        float rowY = rowsTop + rowIndex * ROW_HEIGHT;
        AccountDashboardUiSupportV1.hairline(context, bounds().x(), rowY, bounds().right(), false);
        AccountDashboardContentV1.FillRowV1 row = content.fillRows().get(rowIndex);
        AccountDashboardUiSupportV1.PreparedText[] rowCells = cells.get(rowIndex);
        cursor = bounds().x();
        for (int column = 0; column < 6; column++) {
          float columnWidth = bounds().width() * FRACTIONS[column];
          if (column == 1) {
            float chipWidth = Math.max(34f, Math.min(54f, columnWidth - 6f));
            UiRect chip = UiRect.of(cursor, rowY + 6f, chipWidth, 20f);
            AccountDashboardUiSupportV1.paintSoftChip(context, chip, row.sideTone(), 7f);
            // 成交方向签仅约 34–54px 宽，仍需给共享装甲环带保留 4px 水平安全区；
            // 旧代码只让出 3px，缩放到 1366×768 时“买入/SELL”末笔会贴到右侧倒角。
            int inset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
            rowCells[column].draw(
                context,
                chip.x() + inset,
                chip.y(),
                Math.max(1f, chip.width() - inset * 2f),
                chip.height(),
                AccountDashboardUiSupportV1.softChipText(colors, row.sideTone()),
                1f);
          } else {
            int color = column == 5 ? row.realizedTone().argb(colors) : colors.text();
            rowCells[column].draw(
                context, cursor, rowY, Math.max(1f, columnWidth - 8f), ROW_HEIGHT, color, 1f);
          }
          cursor += columnWidth;
        }
      }
    }
  }

  private static final class RiskActivityNode extends ActivityBodyNode {
    private static final int CAPTION_HEIGHT = 22;
    private static final int ROW_HEIGHT = 38;
    private final AccountDashboardContentV1.ActivityV1 content;
    private final AccountDashboardUiSupportV1.PreparedText caption;
    private final List<AccountDashboardUiSupportV1.PreparedText> times =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> levels =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> descriptions =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> statuses =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();

    RiskActivityNode(AccountDashboardContentV1.ActivityV1 content) {
      super(CAPTION_HEIGHT + Math.max(1, content.riskRows().size()) * ROW_HEIGHT + 8);
      this.content = content;
      caption = AccountDashboardUiSupportV1.left(content.riskCaption(), "default", 12);
      for (AccountDashboardContentV1.RiskEventRowV1 row : content.riskRows()) {
        times.add(AccountDashboardUiSupportV1.left(row.time(), "default", 12));
        levels.add(AccountDashboardUiSupportV1.center(row.levelLabel(), "default", 12));
        descriptions.add(AccountDashboardUiSupportV1.left(row.description(), "default", 13));
        statuses.add(AccountDashboardUiSupportV1.right(row.status(), "default", 12));
      }
    }

    @Override
    String emptyMessage() {
      return content.emptyMessage();
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      caption.layout(Math.max(1, width - 20), context);
      float lineX = assignedBounds.x() + 12f;
      float timeWidth = AccountDashboardUiSupportV1.clamp(width * 0.12f, 76f, 112f);
      float levelWidth = 78f;
      float statusWidth = AccountDashboardUiSupportV1.clamp(width * 0.14f, 62f, 110f);
      float descWidth =
          Math.max(
              70f,
              assignedBounds.right()
                  - statusWidth
                  - 10f
                  - (lineX + 18f + timeWidth + 8f + levelWidth + 10f));
      for (int index = 0; index < times.size(); index++) {
        times.get(index).layout(Math.round(timeWidth), context);
        levels.get(index).layout(Math.round(levelWidth - 8f), context);
        descriptions.get(index).layout(Math.round(descWidth), context);
        statuses.get(index).layout(Math.round(statusWidth), context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      caption.draw(
          context,
          bounds().x(),
          bounds().y(),
          Math.max(1f, bounds().width()),
          CAPTION_HEIGHT,
          colors.mutedText(),
          1f);
      if (content.riskRows().isEmpty()) {
        AccountDashboardUiSupportV1.PreparedText empty =
            AccountDashboardUiSupportV1.center(content.emptyMessage(), "default", 14);
        empty.layout(Math.max(1, Math.round(bounds().width()) - 20), context);
        empty.draw(
            context,
            bounds().x() + 10f,
            bounds().y() + CAPTION_HEIGHT,
            Math.max(1f, bounds().width() - 20f),
            42f,
            colors.mutedText(),
            1f);
        return;
      }
      float lineX = bounds().x() + 12f;
      float top = bounds().y() + CAPTION_HEIGHT;
      float timeWidth = AccountDashboardUiSupportV1.clamp(bounds().width() * 0.12f, 76f, 112f);
      float levelWidth = 78f;
      float statusWidth = AccountDashboardUiSupportV1.clamp(bounds().width() * 0.14f, 62f, 110f);
      float timeX = lineX + 18f;
      float levelX = timeX + timeWidth + 8f;
      float descX = levelX + levelWidth + 10f;
      float descWidth = Math.max(70f, bounds().right() - statusWidth - 10f - descX);
      float lineBottom = top + Math.max(1, content.riskRows().size()) * ROW_HEIGHT;
      context.fill(
          UiRect.of(lineX, top, 1f, Math.max(1f, lineBottom - top)), colors.border(), 0.64f);
      for (int index = 0; index < content.riskRows().size(); index++) {
        AccountDashboardContentV1.RiskEventRowV1 row = content.riskRows().get(index);
        float rowY = top + index * ROW_HEIGHT;
        int tone = row.levelTone().argb(colors);
        context.fillRounded(UiRect.of(lineX - 3.5f, rowY + 11f, 8f, 8f), 4f, tone, 1f);
        times.get(index).draw(context, timeX, rowY, timeWidth, ROW_HEIGHT, colors.mutedText(), 1f);
        float chipWidth = Math.max(40f, Math.min(78f, levels.get(index).measuredWidth() + 16f));
        UiRect chip = UiRect.of(levelX, rowY + 6f, chipWidth, 20f);
        AccountDashboardUiSupportV1.paintSoftChip(context, chip, row.levelTone(), 7f);
        int inset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
        levels
            .get(index)
            .draw(
                context,
                chip.x() + inset,
                chip.y(),
                Math.max(1f, chip.width() - inset * 2f),
                chip.height(),
                AccountDashboardUiSupportV1.softChipText(colors, row.levelTone()),
                1f);
        descriptions
            .get(index)
            .draw(context, descX, rowY, descWidth, ROW_HEIGHT, colors.text(), 1f);
        statuses
            .get(index)
            .draw(
                context,
                bounds().right() - statusWidth,
                rowY,
                statusWidth,
                ROW_HEIGHT,
                colors.mutedText(),
                1f);
      }
    }
  }
}
