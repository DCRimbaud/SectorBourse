/*
 * 测试职责：验证左侧自选/股票轨道的双行列宽、行/符号命中、滚轮窗口、键盘焦点、裁剪和原地更新。
 * 边界：只使用记录绘制上下文和确定性内容，不启动游戏、不读取运行时会话或正式存档。
 * 失败诊断：先检查行、加减号和四字段边界，再检查动作回调、文本省略、clip 配对和内容结构拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MarketRailViewTest {
  @Test
  void sharedRailAlignsTwoLineRowsAndSeparatesRowFromWatchlistHit() {
    AtomicInteger events = new AtomicInteger();
    MarketRailContentV1 content = sampleContent(events, true);
    MarketRailViewV1 view = new MarketRailViewV1(300, 500, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(300f, 500f), context);
    root.paint(context);

    assertTrue(view.rowButton("row-0").bounds().isPositive());
    assertTrue(view.toggleButton("row-0").bounds().isPositive());
    assertFalse(overlaps(view.toggleButton("row-0").bounds(), view.rowButton("row-0").bounds()));
    for (String id : Arrays.asList("row-0", "row-1", "row-2", "row-3")) {
      UiRect row = view.rowButton(id).bounds();
      UiRect name = view.nameBounds(id);
      UiRect price = view.priceBounds(id);
      UiRect meta = view.metaBounds(id);
      UiRect change = view.changeBounds(id);
      assertInside(view.bounds(), row);
      assertInside(view.bounds(), name);
      assertInside(view.bounds(), price);
      assertInside(view.bounds(), meta);
      assertInside(view.bounds(), change);
      assertFalse(overlaps(name, price));
      assertFalse(overlaps(meta, change));
      assertTrue(name.bottom() <= meta.y());
      assertTrue(price.bottom() <= change.y());
      assertTrue(view.toggleButton(id).bounds().right() <= row.x());
    }
    assertFalse(context.fills().isEmpty());
    assertFalse(context.texts().isEmpty());
    assertEquals(context.pushedClips().size(), context.popCount());

    Button tab = view.tabButton("tab-watch");
    Button control = view.controlButton("control-change");
    Button row = view.rowButton("row-1");
    GlyphButton toggle = view.toggleButton("row-1");
    click(root, tab.bounds());
    click(root, control.bounds());
    click(root, row.bounds());
    int beforeToggle = events.get();
    click(root, toggle.bounds());
    assertEquals(beforeToggle + 1, events.get());
    root.requestFocus(toggle);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertEquals(beforeToggle + 2, events.get());
  }

  @Test
  void narrowRailFitsLongCopyAndKeepsOnlyVisibleRowsBounded() {
    AtomicInteger events = new AtomicInteger();
    MarketRailContentV1 content = sampleContent(events, true);
    MarketRailViewV1 view = new MarketRailViewV1(220, 300, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(220f, 300f), context);
    root.paint(context);

    int capacity = MarketRailViewV1.rowCapacity(300, true);
    assertTrue(capacity >= 1);
    for (int index = 0; index < capacity; index++) {
      String id = content.rows().get(index).id();
      UiRect row = view.rowButton(id).bounds();
      assertTrue(row.isPositive());
      assertInside(view.bounds(), row);
      assertInside(view.bounds(), view.nameBounds(id));
      assertInside(view.bounds(), view.priceBounds(id));
      assertInside(view.bounds(), view.metaBounds(id));
      assertInside(view.bounds(), view.changeBounds(id));
      assertFalse(overlaps(view.nameBounds(id), view.priceBounds(id)));
      assertFalse(overlaps(view.metaBounds(id), view.changeBounds(id)));
    }
    for (int index = capacity; index < content.rows().size(); index++) {
      String id = content.rows().get(index).id();
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalArgumentException.class, () -> view.rowButton(id));
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalArgumentException.class, () -> view.toggleButton(id));
    }
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("...")));
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void railMarksStockAndKeepsFullFactionNameOnOneLineAtNarrowWidth() {
    MarketRailContentV1 content =
        MarketRailContentV1.builder()
            .title("自选行情")
            .columns("公司", "最新", "周涨跌")
            .rows(
                Arrays.asList(
                    new MarketRailContentV1.RowV1(
                        "row-tian-gong",
                        "天工集团",
                        "118.00",
                        "天工联合船舶设计局 · ABC",
                        "+2.10%",
                        MarketRailContentV1.ToneV1.POSITIVE,
                        "股票",
                        MarketRailContentV1.ToneV1.ACCENT,
                        true,
                        false,
                        MarketRailViewTest::noOp,
                        MarketRailViewTest::noOp)))
            .emptyMessage("自选列表为空")
            .build();
    MarketRailViewV1 view = new MarketRailViewV1(240, 260, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(240f, 260f), context);
    root.paint(context);

    assertTrue(context.texts().stream().anyMatch(value -> value.startsWith("股票:")));
    assertTrue(
        context.texts().stream()
            .anyMatch(
                value -> value.startsWith("天工联合船舶设计局 · ABC:") || value.startsWith("天工联合船舶设计局:")),
        context.texts().toString());
    assertFalse(context.texts().stream().anyMatch(value -> value.startsWith("天工联合船舶...")));
    assertTrue(view.nameBounds("row-tian-gong").bottom() <= view.metaBounds("row-tian-gong").y());
    assertFalse(overlaps(view.nameBounds("row-tian-gong"), view.priceBounds("row-tian-gong")));
  }

  @Test
  void updateContentKeepsRetainedButtonsAndAppliesRowScrollUpdatesInPlace() {
    AtomicInteger events = new AtomicInteger();
    List<Integer> scrollDeltas = new ArrayList<Integer>();
    MarketRailContentV1 initial = sampleContent(events, true, scrollDeltas);
    MarketRailViewV1 view = new MarketRailViewV1(300, 500, initial);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(300f, 500f), context);
    root.paint(context);
    Button originalRow = view.rowButton("row-0");
    GlyphButton originalToggle = view.toggleButton("row-0");

    MarketRailContentV1 updated = copyWith(initial, events, "更新后的公司名称", true, false, false);
    assertTrue(view.updateContent(updated));
    assertSame(originalRow, view.rowButton("row-0"));
    assertSame(originalToggle, view.toggleButton("row-0"));
    root.layout(UiRect.viewport(300f, 500f), context);
    UiFrameworkTestSupport.RecordingRenderContext repaint = context();
    root.paint(repaint);
    assertTrue(repaint.texts().stream().anyMatch(value -> value.contains("更新后")));

    MarketRailContentV1 changedWatch = copyWith(initial, events, "changed", false, false, false);
    assertTrue(view.updateContent(changedWatch));
    assertEquals(GlyphButton.Kind.PLUS, originalToggle.kind());
    MarketRailContentV1 changedSelection = copyWith(initial, events, "changed", true, true, false);
    assertTrue(view.updateContent(changedSelection));
    assertTrue(originalRow.isSelected());
    MarketRailContentV1 changedTab = copyWith(initial, events, "changed", true, false, true);
    assertFalse(view.updateContent(changedTab));
    assertTrue(view.updateContent(initial));
    UiRect rowBounds = view.rowButton("row-0").bounds();
    float rowX = rowBounds.x() + rowBounds.width() * 0.5f;
    float rowY = rowBounds.y() + rowBounds.height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(rowX, rowY, -1f)));
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(rowX, rowY, 1f)));
    root.requestFocus(view.rowButton("row-0"));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_DOWN, 0)));
    assertEquals(Arrays.asList(2, 1), scrollDeltas);
    MarketRailContentV1 empty =
        MarketRailContentV1.builder().title("自选行情").emptyMessage("当前没有可显示的自选标的").build();
    MarketRailViewV1 emptyView = new MarketRailViewV1(220, 160, empty);
    UiRoot emptyRoot = new UiRoot(emptyView);
    UiFrameworkTestSupport.RecordingRenderContext emptyContext = context();
    emptyRoot.layout(UiRect.viewport(220f, 160f), emptyContext);
    emptyRoot.paint(emptyContext);
    assertTrue(emptyContext.texts().stream().anyMatch(value -> value.contains("当前没有可显示的自选标的")));
  }

  @Test
  void scrollbarJumpsToLastWindowAndDragsWithoutActivatingRows() {
    int totalRows = 50;
    int capacity = MarketRailViewV1.rowCapacity(300, false);
    List<Integer> clickDeltas = new ArrayList<Integer>();
    AtomicInteger rowActivations = new AtomicInteger();
    MarketRailViewV1 clickView =
        new MarketRailViewV1(
            300, 300, scrollContent(totalRows, capacity, 0, clickDeltas, rowActivations));
    UiRoot clickRoot = new UiRoot(clickView);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    clickRoot.layout(UiRect.viewport(300f, 300f), context);
    clickRoot.paint(context);

    float scrollbarX = clickView.bounds().right() - 4f;
    float trackBottom = clickView.rowButton("row-" + (capacity - 1)).bounds().bottom() - 2f;
    // 行按钮必须停在槽位左侧；命中轨道时根节点返回轨道宿主而不是列表行。
    assertSame(clickView, clickRoot.hitTest(scrollbarX, trackBottom));
    assertTrue(clickRoot.dispatchInput(UiInputEventV1.pointerDown(scrollbarX, trackBottom, 0)));
    assertTrue(clickRoot.dispatchInput(UiInputEventV1.pointerUp(scrollbarX, trackBottom, 0)));
    assertEquals(Collections.singletonList(totalRows - capacity), clickDeltas);
    assertEquals(0, rowActivations.get());

    List<Integer> dragDeltas = new ArrayList<Integer>();
    MarketRailViewV1 dragView =
        new MarketRailViewV1(
            300, 300, scrollContent(totalRows, capacity, 0, dragDeltas, new AtomicInteger()));
    UiRoot dragRoot = new UiRoot(dragView);
    dragRoot.layout(UiRect.viewport(300f, 300f), context);
    float dragX = dragView.bounds().right() - 4f;
    float trackTop = dragView.rowButton("row-0").bounds().y() + 3f;
    float dragBottom = dragView.rowButton("row-" + (capacity - 1)).bounds().bottom() - 2f;
    assertTrue(dragRoot.dispatchInput(UiInputEventV1.pointerDown(dragX, trackTop, 0)));
    assertTrue(dragRoot.dispatchInput(UiInputEventV1.pointerMove(dragX, dragBottom, 0)));
    assertEquals(totalRows - capacity, dragDeltas.get(0).intValue());
    // 即使指针已经越出侧栏，仍保持指针捕获并继续由当前拖动目标接收事件。
    assertTrue(dragRoot.dispatchInput(UiInputEventV1.pointerMove(dragX, -100f, 0)));
    assertTrue(dragRoot.hasPointerCapture());
    assertTrue(dragRoot.dispatchInput(UiInputEventV1.pointerUp(dragX, -100f, 0)));
    assertFalse(dragRoot.hasPointerCapture());

    List<Integer> backDeltas = new ArrayList<Integer>();
    MarketRailViewV1 bottomView =
        new MarketRailViewV1(
            300,
            300,
            scrollContent(
                totalRows, capacity, totalRows - capacity, backDeltas, new AtomicInteger()));
    UiRoot bottomRoot = new UiRoot(bottomView);
    bottomRoot.layout(UiRect.viewport(300f, 300f), context);
    float bottomX = bottomView.bounds().right() - 4f;
    float bottomY = bottomView.rowButton("row-" + (capacity - 1)).bounds().bottom() - 3f;
    assertTrue(bottomRoot.dispatchInput(UiInputEventV1.pointerDown(bottomX, bottomY, 0)));
    assertTrue(bottomRoot.dispatchInput(UiInputEventV1.pointerMove(bottomX, -100f, 0)));
    assertEquals(Collections.singletonList(-(totalRows - capacity)), backDeltas);
    assertTrue(bottomRoot.dispatchInput(UiInputEventV1.pointerUp(bottomX, -100f, 0)));
  }

  @Test
  void longPeriodControlGetsMeasuredWidthWithoutOverlappingOtherControls() {
    String[][] labelSets = {
      {"涨跌", "市值", "势力", "开局至今 >"},
      {"Change", "Mkt cap", "FAC", "Since start >"}
    };
    for (String[] labels : labelSets) {
      AtomicInteger events = new AtomicInteger();
      List<MarketRailContentV1.ActionV1> controls =
          Arrays.asList(
              action("control-change", labels[0], true, true, events),
              action("control-cap", labels[1], true, false, events),
              action("control-group", labels[2], true, false, events),
              action("control-period", labels[3], true, false, events));
      MarketRailContentV1 content =
          MarketRailContentV1.builder()
              .title("自选行情")
              .countText("1")
              .columns("公司", "最新", labels[3])
              .controls(controls)
              .rows(
                  Collections.singletonList(
                      new MarketRailContentV1.RowV1(
                          "row-0",
                          "公司",
                          "10.00",
                          "势力",
                          "+1.00%",
                          MarketRailContentV1.ToneV1.POSITIVE,
                          "股票",
                          MarketRailContentV1.ToneV1.ACCENT,
                          true,
                          false,
                          MarketRailViewTest::noOp,
                          MarketRailViewTest::noOp)))
              .build();
      MarketRailViewV1 view = new MarketRailViewV1(300, 400, content);
      UiRoot root = new UiRoot(view);
      UiFrameworkTestSupport.RecordingRenderContext context = context();
      root.layout(UiRect.viewport(300f, 400f), context);
      root.paint(context);

      String[] ids = {"control-change", "control-cap", "control-group", "control-period"};
      UiRect previous = null;
      for (String id : ids) {
        UiRect current = view.controlButton(id).bounds();
        assertInside(view.bounds(), current);
        assertTrue(current.width() >= 34f);
        if (previous != null) {
          assertFalse(overlaps(previous, current));
          assertTrue(previous.right() <= current.x() + 0.01f);
        }
        previous = current;
      }
      Button period = view.controlButton("control-period");
      int measured =
          period.measure(MeasureSpec.unspecified(), MeasureSpec.exactly(22), context).width();
      assertTrue(
          period.bounds().width() >= measured,
          labels[3] + " width=" + period.bounds().width() + " measured=" + measured);
      assertTrue(
          context.texts().stream().anyMatch(text -> text.startsWith(labels[3] + ":")),
          "full period label must render on one line: " + labels[3]);
    }
  }

  private static MarketRailContentV1 scrollContent(
      int totalRows,
      int visibleRows,
      int firstVisibleRow,
      List<Integer> deltas,
      AtomicInteger activations) {
    List<MarketRailContentV1.RowV1> rows = new ArrayList<MarketRailContentV1.RowV1>();
    for (int index = 0; index < totalRows; index++) {
      rows.add(
          new MarketRailContentV1.RowV1(
              "row-" + index,
              "公司 " + index,
              String.format(java.util.Locale.ROOT, "%.2f", 10d + index),
              "势力 " + index,
              index % 2 == 0 ? "+1.00%" : "-1.00%",
              index % 2 == 0
                  ? MarketRailContentV1.ToneV1.POSITIVE
                  : MarketRailContentV1.ToneV1.NEGATIVE,
              "股票",
              MarketRailContentV1.ToneV1.ACCENT,
              false,
              false,
              activations::incrementAndGet,
              () -> {}));
    }
    return MarketRailContentV1.builder()
        .title("行情")
        .countText(Integer.toString(totalRows))
        .columns("公司", "最新", "涨跌")
        .scroll(new RailScrollV1(firstVisibleRow, visibleRows, totalRows, deltas::add))
        .rows(rows)
        .build();
  }

  private static MarketRailContentV1 sampleContent(
      AtomicInteger events, boolean selectedSecondRow) {
    return sampleContent(events, selectedSecondRow, new ArrayList<Integer>());
  }

  private static MarketRailContentV1 sampleContent(
      AtomicInteger events, boolean selectedSecondRow, List<Integer> scrollDeltas) {
    List<MarketRailContentV1.ActionV1> tabs =
        Arrays.asList(
            action("tab-watch", "自选", true, true, events),
            action("tab-stock", "股票", true, false, events),
            action("tab-position", "持仓", true, false, events));
    List<MarketRailContentV1.ActionV1> controls =
        Arrays.asList(
            action("control-change", "涨跌", true, true, events),
            action("control-cap", "市值", true, false, events),
            action("control-group", "势力", true, false, events),
            action("control-period", "周", true, false, events));
    List<MarketRailContentV1.RowV1> rows = new ArrayList<MarketRailContentV1.RowV1>();
    for (int index = 0; index < 22; index++) {
      String name =
          index == 0 ? "超长公司名称与 Long English company name for rail clipping" : "星际公司 " + index;
      rows.add(
          new MarketRailContentV1.RowV1(
              "row-" + index,
              name,
              String.format(java.util.Locale.ROOT, "%.2f", 12.5d + index * 1.7d),
              index == 0 ? "霸主 · SXB01" : "独立 · SXB" + (index + 1),
              String.format(java.util.Locale.ROOT, "%+.2f%%", (index % 2 == 0 ? 1 : -1) * 1.25d),
              index % 2 == 0
                  ? MarketRailContentV1.ToneV1.POSITIVE
                  : MarketRailContentV1.ToneV1.NEGATIVE,
              "股票",
              MarketRailContentV1.ToneV1.ACCENT,
              selectedSecondRow && index == 1,
              index == 0,
              () -> events.incrementAndGet(),
              () -> events.incrementAndGet()));
    }
    return MarketRailContentV1.builder()
        .title("自选行情")
        .countText("24")
        .columns("公司", "最新", "周涨跌")
        .tabs(tabs)
        .controls(controls)
        .scroll(new RailScrollV1(0, rows.size(), 24, scrollDeltas::add))
        .rows(rows)
        .emptyMessage("当前没有可显示的自选标的")
        .build();
  }

  private static MarketRailContentV1 copyWith(
      MarketRailContentV1 source,
      AtomicInteger events,
      String firstName,
      boolean firstWatched,
      boolean firstSelected,
      boolean switchTab) {
    List<MarketRailContentV1.ActionV1> tabs = new ArrayList<MarketRailContentV1.ActionV1>();
    for (MarketRailContentV1.ActionV1 tab : source.tabs()) {
      tabs.add(
          new MarketRailContentV1.ActionV1(
              tab.id(),
              tab.label(),
              tab.enabled(),
              switchTab ? tab.id().equals("tab-stock") : tab.id().equals("tab-watch"),
              tab.tone(),
              tab.activation()));
    }
    List<MarketRailContentV1.RowV1> rows = new ArrayList<MarketRailContentV1.RowV1>();
    for (int index = 0; index < 22; index++) {
      MarketRailContentV1.RowV1 old = source.rows().get(index);
      rows.add(
          new MarketRailContentV1.RowV1(
              old.id(),
              index == 0 ? firstName : old.name(),
              index == 0 ? "999.99" : old.priceText(),
              index == 0 ? "霸主 · SXB01" : old.metaText(),
              index == 0 ? "-9.99%" : old.changeText(),
              index == 0 ? MarketRailContentV1.ToneV1.NEGATIVE : old.tone(),
              old.assetTag(),
              old.assetTone(),
              index == 0 ? firstSelected : old.selected(),
              index == 0 ? firstWatched : old.watched(),
              old.selectActivation(),
              old.toggleWatchlistActivation()));
    }
    return MarketRailContentV1.builder()
        .title(source.title())
        .countText("25")
        .columns(source.nameHeader(), source.priceHeader(), source.changeHeader())
        .tabs(tabs)
        .controls(source.controls())
        .scroll(new RailScrollV1(0, rows.size(), 24, ignored -> {}))
        .rows(rows)
        .emptyMessage(source.emptyMessage())
        .build();
  }

  private static MarketRailContentV1.ActionV1 action(
      String id, String label, boolean enabled, boolean selected, AtomicInteger events) {
    return new MarketRailContentV1.ActionV1(
        id,
        label,
        enabled,
        selected,
        MarketRailContentV1.ToneV1.INFO,
        () -> events.incrementAndGet());
  }

  private static UiFrameworkTestSupport.RecordingRenderContext context() {
    return new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
  }

  private static void noOp() {
    return;
  }

  private static void click(UiRoot root, UiRect bounds) {
    float x = bounds.x() + bounds.width() * 0.5f;
    float y = bounds.y() + bounds.height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
  }

  private static boolean overlaps(UiRect left, UiRect right) {
    return left.x() < right.right()
        && right.x() < left.right()
        && left.y() < right.bottom()
        && right.y() < left.bottom();
  }

  private static void assertInside(UiRect outer, UiRect inner) {
    assertTrue(inner.x() >= outer.x() - 0.01f);
    assertTrue(inner.y() >= outer.y() - 0.01f);
    assertTrue(inner.right() <= outer.right() + 0.01f);
    assertTrue(inner.bottom() <= outer.bottom() + 0.01f);
  }
}
