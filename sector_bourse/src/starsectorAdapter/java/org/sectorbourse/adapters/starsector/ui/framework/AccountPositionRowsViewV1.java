/*
 * 职责：绘制账户持仓表的固定行高、八列文本、方向芯片、占比轨道、悬停与选中反馈，并分发持仓选择动作。
 * 数据流：AccountDashboardContentV1.PositionsV1 提供不可变行模型和选择回调，本节点只负责滚动内容测量、命中和绘制。
 * 不变量：行高固定 52px；只有按下后在同一行释放才选择检查器目标，取消捕获或行外释放不触发；不直接修改仓位、资金或账本；选中索引必须与行集合边界一致。
 * 边界：作为顶层生产 UiNode 进入数据链清单和类加载器方法校验；不读取会话、存档或外层 View 私有状态。
 * 失败语义：空行集合按零内容高度布局，越界命中返回 false；构造时要求行列表非空值且元素非 null。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 账户持仓表的生产可交互行容器；由 AccountDashboardViewV1 嵌入唯一 ScrollView。 */
final class AccountPositionRowsViewV1 extends UiNode {
  static final int ROW_HEIGHT = 52;
  static final float[] FRACTIONS = {0.25f, 0.08f, 0.10f, 0.11f, 0.11f, 0.13f, 0.12f, 0.10f};
  static final int FIRST_COLUMN_INSET = 8;
  static final int FIRST_COLUMN_TRAILING_GAP = 8;
  static final int CELL_TRAILING_GAP = 6;

  private final List<AccountDashboardContentV1.PositionRowV1> rows;
  private final AccountDashboardUiSupportV1.PreparedText[][] cells;
  private final float[] directionChipWidths;
  private int selectedIndex = -1;
  private int hoveredIndex = -1;
  // pointer-down 只记录待提交行；释放点必须回到同一行才通知回调，取消捕获则直接丢弃。
  private int pressedIndex = -1;

  AccountPositionRowsViewV1(
      List<AccountDashboardContentV1.PositionRowV1> rows, String selectedRowId) {
    super(UiStyle.of().fillWidth(true));
    this.rows = Objects.requireNonNull(rows, "rows");
    cells = new AccountDashboardUiSupportV1.PreparedText[rows.size()][8];
    directionChipWidths = new float[rows.size()];
    for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
      AccountDashboardContentV1.PositionRowV1 row =
          Objects.requireNonNull(rows.get(rowIndex), "position row");
      if (row.rowId().equals(selectedRowId)) {
        selectedIndex = rowIndex;
      }
      cells[rowIndex][0] =
          AccountDashboardUiSupportV1.left(row.companyName(), "insignia15LTaa", 15);
      cells[rowIndex][1] =
          AccountDashboardUiSupportV1.center(row.directionLabel(), "insignia15LTaa", 13);
      cells[rowIndex][2] = AccountDashboardUiSupportV1.right(row.quantity(), "default", 14);
      cells[rowIndex][3] = AccountDashboardUiSupportV1.right(row.averageCost(), "default", 14);
      cells[rowIndex][4] = AccountDashboardUiSupportV1.right(row.lastPrice(), "default", 14);
      cells[rowIndex][5] =
          AccountDashboardUiSupportV1.right(row.marketValue(), "insignia15LTaa", 14);
      cells[rowIndex][6] = AccountDashboardUiSupportV1.right(row.pnl(), "insignia15LTaa", 14);
      cells[rowIndex][7] = AccountDashboardUiSupportV1.right(row.shareLabel(), "default", 13);
    }
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(
        style(), widthSpec, heightSpec, 400, Math.max(1, rows.size() * ROW_HEIGHT));
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int width = Math.max(1, Math.round(assignedBounds.width()));
    for (int rowIndex = 0; rowIndex < cells.length; rowIndex++) {
      for (int column = 0; column < 8; column++) {
        int columnWidth =
            Math.max(
                1,
                Math.round(width * FRACTIONS[column])
                    - (column == 0
                        ? FIRST_COLUMN_INSET + FIRST_COLUMN_TRAILING_GAP
                        : column == 1 ? 12 : CELL_TRAILING_GAP));
        cells[rowIndex][column].layout(columnWidth, context);
      }
      // 方向芯片宽度必须按当前字体真实自然宽度加两侧紧凑安全边距，而不是固定顶到 44px。
      // 英文 “Short” 需要约 38px 字形宽度；只给 36px 会在预览与实机同时出现省略号。
      // 上限仍限制在方向列宽减 2px，保证不会侵入下一列文本或破坏固定列扫描线。
      float directionColumnWidth = width * FRACTIONS[1];
      float desiredChipWidth =
          cells[rowIndex][1].naturalWidth(context) + UiBoxes.ARMOR_TEXT_INSET_COMPACT * 2f;
      directionChipWidths[rowIndex] =
          Math.max(
              1f,
              Math.min(Math.max(1f, directionColumnWidth - 2f), Math.max(32f, desiredChipWidth)));
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    if (!bounds().isPositive() || rows.isEmpty()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
      AccountDashboardContentV1.PositionRowV1 row = rows.get(rowIndex);
      float rowY = bounds().y() + rowIndex * ROW_HEIGHT;
      UiRect rowBounds = UiRect.of(bounds().x(), rowY, bounds().width(), ROW_HEIGHT - 1f);
      boolean selected = rowIndex == selectedIndex;
      boolean hovered = rowIndex == hoveredIndex;
      int rowSurface =
          rowIndex == selectedIndex
              ? TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.focus(), 0.04f)
              : rowIndex == hoveredIndex
                  ? TradingWorkstationPaletteV1.mixRgb(
                      AccountDashboardUiSupportV1.panelSurface(colors), colors.surface(), 0.56f)
                  : AccountDashboardUiSupportV1.panelSurface(colors);
      // 防复发：不能只给选中、悬停行装甲面而让普通行退化成一条底线；滚动时整张表会被切碎，
      // 悬停移走后甚至无法判断行边界属于哪一项。这里让每行常驻同一块轻装甲板，仅用外圈
      // 强调色区分默认、悬停、选中，形状与文字位置不跳变，也不在选中时改行高。
      UiRoundedGlassPaintV1.fillPanel(
          context,
          rowBounds.inset(1f),
          rowSurface,
          1f,
          10f,
          colors.focus(),
          selected ? 0.48f : hovered ? 0.18f : 0.04f);
      float cursor = bounds().x();
      for (int column = 0; column < 8; column++) {
        float columnWidth = bounds().width() * FRACTIONS[column];
        if (column == 1) {
          float chipWidth = directionChipWidths[rowIndex];
          UiRect chip = UiRect.of(cursor, rowY + (ROW_HEIGHT - 24f) * 0.5f, chipWidth, 24f);
          AccountDashboardUiSupportV1.paintSoftChip(context, chip, row.directionTone(), 8f);
          // 方向芯片同样经过共享三层装甲，文本必须按紧凑安全边距内缩；
          // 此前左右各 3px 会让加粗中文与英文缩写在缩放下压到外圈。
          int chipInset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
          cells[rowIndex][column].draw(
              context,
              chip.x() + chipInset,
              chip.y(),
              Math.max(1f, chip.width() - chipInset * 2f),
              chip.height(),
              AccountDashboardUiSupportV1.softChipText(colors, row.directionTone()),
              1f);
        } else if (column == 7) {
          cells[rowIndex][column].draw(
              context,
              cursor,
              rowY + 4f,
              Math.max(1f, columnWidth - 6f),
              22f,
              colors.mutedText(),
              1f);
          UiRect track =
              UiRect.of(cursor, rowY + ROW_HEIGHT - 12f, Math.max(1f, columnWidth - 10f), 8f);
          AccountDashboardUiSupportV1.paintProgressTrack(
              context, track, Math.min(1f, row.shareFraction() / 0.45f), row.companyColorArgb());
        } else {
          float cellX = cursor + (column == 0 ? FIRST_COLUMN_INSET : 0f);
          float cellWidth =
              Math.max(
                  1f,
                  columnWidth
                      - (column == 0
                          ? FIRST_COLUMN_INSET + FIRST_COLUMN_TRAILING_GAP
                          : CELL_TRAILING_GAP));
          int color =
              column == 0
                  ? colors.ensureContrast(
                      row.companyColorArgb() != 0 ? row.companyColorArgb() : colors.text(),
                      rowSurface,
                      7.0d)
                  : column == 6
                      ? AccountDashboardUiSupportV1.toneText(colors, row.pnlTone(), rowSurface)
                      : colors.readableText(colors.text(), rowSurface);
          cells[rowIndex][column].draw(
              context, cellX, rowY, cellWidth, rowBounds.height(), color, 1f);
        }
        cursor += columnWidth;
      }
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      int next = rowAt(event.x(), event.y());
      if (hoveredIndex != next) {
        hoveredIndex = next;
        invalidate(bounds());
      }
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      int index = rowAt(event.x(), event.y());
      if (index < 0) {
        return false;
      }
      pressedIndex = index;
      hoveredIndex = index;
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressedIndex >= 0) {
      int released = rowAt(event.x(), event.y());
      int pressed = pressedIndex;
      pressedIndex = -1;
      if (released == pressed && pressed < rows.size()) {
        // 只有原行内松开才切换检查器目标并调用真实选择回调；拖出或取消保持原选中不变。
        selectedIndex = pressed;
        rows.get(pressed).selectionAction().run();
      }
      invalidate(bounds());
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    if (hoveredIndex == -1 && pressedIndex == -1) {
      return;
    }
    hoveredIndex = -1;
    // 指针被 UiRoot 捕获时离开不会进入此回调；滚动平移或真实未捕获移出则同时丢弃按压。
    pressedIndex = -1;
    invalidate(bounds());
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (pressedIndex < 0) {
      return;
    }
    // 宿主按键轮询确认抬起但丢失 pointer-up 时，丢弃挂起行，避免下一次独立抬起误选旧行。
    pressedIndex = -1;
    invalidate(bounds());
  }

  /** 返回按下挂起行是否会在给定释放点真正提交；仅由数据链观察器在 pointer-up 时查询。 */
  boolean activatesAt(float x, float y) {
    return pressedIndex >= 0 && rowAt(x, y) == pressedIndex;
  }

  private int rowAt(float x, float y) {
    if (bounds() == null || !bounds().contains(x, y) || rows.isEmpty()) {
      return -1;
    }
    int index = (int) ((y - bounds().y()) / ROW_HEIGHT);
    return index >= 0 && index < rows.size() ? index : -1;
  }
}
