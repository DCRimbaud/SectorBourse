/*
 * 测试职责：验证公司左栏搜索框、筛选、清空、分页、动态行替换、焦点、长文案、裁剪和构造失败边界。
 * 边界：仅使用记录绘制上下文和确定性内容，不启动游戏、不读取运行时或正式存档。
 * 失败诊断：先检查控件尺寸与点击动作，再检查搜索焦点保持、动态行更新、clip 配对和非法输入拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CompanyRailViewTest {
  @Test
  void sharedCompanyRailUsesRealSearchAndSeparatesActionsRowsAndStatus() {
    AtomicInteger events = new AtomicInteger();
    List<String> changed = new ArrayList<String>();
    CompanyRailContentV1 content = sampleContent(events, changed, false);
    CompanyRailViewV1 view = new CompanyRailViewV1(300, 600, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(300f, 600f), context);
    root.paint(context);

    assertTrue(view.searchField().bounds().isPositive());
    assertTrue(view.applyButton().bounds().isPositive());
    assertTrue(view.filterButton(0).bounds().isPositive());
    assertTrue(view.filterButton(2).bounds().isPositive());
    assertFalse(view.clearButton().bounds().isPositive());
    assertFalse(view.previousButton().bounds().isPositive());
    assertTrue(view.rowButton(0).bounds().isPositive());
    assertTrue(view.rowButton(2).bounds().isPositive());
    assertFalse(view.rowButton(3).bounds().isPositive());
    assertFalse(overlaps(view.searchField().bounds(), view.applyButton().bounds()));
    assertFalse(view.rowButton(0).bounds().right() > view.bounds().right());
    assertFalse(context.texts().isEmpty());
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("星际冶金")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("正常")));
    assertEquals(context.pushedClips().size(), context.popCount());

    click(root, view.applyButton().bounds());
    click(root, view.filterButton(0).bounds());
    click(root, view.rowButton(1).bounds());
    assertEquals(3, events.get());

    click(root, view.searchField().bounds());
    assertTrue(view.searchField().isFocused());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(KeyboardCodes.A, 0, 'a')));
    assertTrue(changed.contains("a"));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertTrue(changed.contains("cancel"));
    root.requestFocus(null);
    assertFalse(view.searchField().isFocused());
  }

  @Test
  void updateContentReplacesRowsClearAndPagerWithoutReplacingOrBlurringSearchField() {
    AtomicInteger events = new AtomicInteger();
    List<String> changed = new ArrayList<String>();
    CompanyRailContentV1 initial = sampleContent(events, changed, false);
    CompanyRailViewV1 view = new CompanyRailViewV1(300, 600, initial);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(300f, 600f), context);
    root.paint(context);
    TradingTextFieldV1 originalSearch = view.searchField();
    click(root, originalSearch.bounds());
    assertTrue(originalSearch.isFocused());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(KeyboardCodes.A, 0, 'x')));
    assertTrue(view.searchText().equals("x"));

    CompanyRailContentV1 updated = sampleContent(events, changed, true);
    assertTrue(view.updateContent(updated));
    assertSame(originalSearch, view.searchField());
    assertTrue(originalSearch.isFocused());
    assertEquals("x", view.searchText());
    root.layout(UiRect.viewport(300f, 600f), context);
    UiFrameworkTestSupport.RecordingRenderContext repaint = context();
    root.paint(repaint);

    assertTrue(view.clearButton().bounds().isPositive());
    assertTrue(view.previousButton().bounds().isPositive());
    assertTrue(view.nextButton().bounds().isPositive());
    assertTrue(view.rowButton(4).bounds().isPositive());
    assertTrue(repaint.texts().stream().anyMatch(value -> value.contains("新增公司")));
    assertTrue(repaint.texts().stream().anyMatch(value -> value.contains("1/2")));
    click(root, view.rowButton(4).bounds());
    assertEquals(1, events.get(), "row activation");
    assertTrue(view.clearButton().isEnabled());
    assertSame(
        view.clearButton(),
        root.hitTest(
            view.clearButton().bounds().x() + view.clearButton().bounds().width() * 0.5f,
            view.clearButton().bounds().y() + view.clearButton().bounds().height() * 0.5f));
    float clearX = view.clearButton().bounds().x() + view.clearButton().bounds().width() * 0.5f;
    float clearY = view.clearButton().bounds().y() + view.clearButton().bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(clearX, clearY, 0)));
    assertTrue(view.clearButton().isPressed());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(clearX, clearY, 0)));
    assertEquals(2, events.get(), "clear activation");
    click(root, view.previousButton().bounds());
    assertEquals(3, events.get(), "previous activation");
    click(root, view.nextButton().bounds());
    assertEquals(4, events.get(), "next activation");

    CompanyRailContentV1 changedSearchId =
        CompanyRailContentV1.builder()
            .search(
                new CompanyRailContentV1.SearchV1(
                    "different-search",
                    "",
                    "搜索",
                    "查找",
                    true,
                    () -> events.incrementAndGet(),
                    ignored -> events.incrementAndGet(),
                    ignored -> events.incrementAndGet(),
                    () -> events.incrementAndGet()))
            .rows(updated.rows())
            .build();
    assertFalse(view.updateContent(changedSearchId));
  }

  @Test
  void narrowRailEllipsizesLongNamesCapsRowsAndRejectsInvalidContent() {
    AtomicInteger events = new AtomicInteger();
    String longName = "超长公司名称与 Long English company name for retained rail clipping";
    List<CompanyRailContentV1.RowV1> rows = new ArrayList<CompanyRailContentV1.RowV1>();
    for (int index = 0; index < 40; index++) {
      rows.add(
          new CompanyRailContentV1.RowV1(
              "row-" + index,
              index == 0 ? longName : "公司 " + index,
              "退市审查",
              CompanyRailContentV1.ToneV1.NEGATIVE,
              index == 1,
              () -> events.incrementAndGet()));
    }
    CompanyRailContentV1 content =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .countText("40 家")
            .columns("公司", "状态")
            .search(search(events))
            .clearAction(
                new CompanyRailContentV1.ActionV1(
                    "clear",
                    "清除",
                    true,
                    false,
                    CompanyRailContentV1.ToneV1.INFO,
                    () -> events.incrementAndGet()))
            .rows(rows)
            .emptyMessage("没有公司")
            .build();
    CompanyRailViewV1 view = new CompanyRailViewV1(220, 300, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(220f, 300f), context);
    root.paint(context);

    int capacity = CompanyRailViewV1.rowCapacity(300, true);
    assertTrue(capacity >= 1 && capacity < rows.size());
    for (int index = 0; index < view.rowPoolSize(); index++) {
      boolean visible = view.rowButton(index).bounds().isPositive();
      assertEquals(index < capacity, visible);
    }
    assertTrue(view.focusTargets().size() <= capacity + 8);
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("...")));
    assertEquals(context.pushedClips().size(), context.popCount());

    CompanyRailContentV1 empty =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .search(search(events))
            .rows(new ArrayList<CompanyRailContentV1.RowV1>())
            .emptyMessage("没有符合当前搜索与筛选条件的公司")
            .build();
    CompanyRailViewV1 emptyView = new CompanyRailViewV1(220, 180, empty);
    UiRoot emptyRoot = new UiRoot(emptyView);
    UiFrameworkTestSupport.RecordingRenderContext emptyContext = context();
    emptyRoot.layout(UiRect.viewport(220f, 180f), emptyContext);
    emptyRoot.paint(emptyContext);
    assertTrue(emptyContext.texts().stream().anyMatch(value -> value.contains("没有符合")));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyRailContentV1.builder()
                .search(search(events))
                .rows(Arrays.asList(rows.get(0), rows.get(0)))
                .build());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CompanyRailContentV1.SearchV1(
                "bad",
                "bad\nquery",
                "搜索",
                "查找",
                true,
                CompanyRailViewTest::noOp,
                ignored -> CompanyRailViewTest.noOp(),
                ignored -> CompanyRailViewTest.noOp(),
                CompanyRailViewTest::noOp));
    assertThrows(IllegalArgumentException.class, () -> new CompanyRailViewV1(0, 200, content));
  }

  @Test
  void industryFilterButtonShowsSelectedNameInPlace() {
    AtomicInteger events = new AtomicInteger();
    CompanyRailContentV1 initial =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .search(search(events))
            .filters(
                Arrays.asList(
                    action("faction", "势力", events),
                    action("industry", "行业", events),
                    action("status", "状态", events)))
            .rows(Collections.<CompanyRailContentV1.RowV1>emptyList())
            .emptyMessage("没有公司")
            .build();
    CompanyRailViewV1 view = new CompanyRailViewV1(300, 600, initial);
    assertEquals("行业", view.filterButton(1).label());

    CompanyRailContentV1 selected =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .search(search(events))
            .filters(
                Arrays.asList(
                    action("faction", "势力", events),
                    new CompanyRailContentV1.ActionV1(
                        "industry",
                        "采矿",
                        true,
                        true,
                        CompanyRailContentV1.ToneV1.ACCENT,
                        events::incrementAndGet),
                    action("status", "状态", events)))
            .rows(Collections.<CompanyRailContentV1.RowV1>emptyList())
            .emptyMessage("没有公司")
            .build();
    assertTrue(view.updateContent(selected));
    assertEquals("采矿", view.filterButton(1).label());
    assertEquals("行业", initial.filters().get(1).label());
  }

  private static CompanyRailContentV1 sampleContent(
      AtomicInteger events, List<String> changed, boolean expanded) {
    List<CompanyRailContentV1.RowV1> rows = new ArrayList<CompanyRailContentV1.RowV1>();
    rows.add(
        row("instrument:a", "星际冶金集团", "正常", CompanyRailContentV1.ToneV1.POSITIVE, false, events));
    rows.add(
        row("instrument:b", "远洋系统集团", "停牌", CompanyRailContentV1.ToneV1.WARNING, true, events));
    rows.add(row("catalog:c", "远望边疆工业", "候选", CompanyRailContentV1.ToneV1.MUTED, false, events));
    if (expanded) {
      rows.add(
          row("instrument:d", "深锚资源系统", "正常", CompanyRailContentV1.ToneV1.POSITIVE, false, events));
      rows.add(
          row("instrument:e", "新增公司", "退市审查", CompanyRailContentV1.ToneV1.NEGATIVE, false, events));
    }
    CompanyRailContentV1.BuilderV1 builder =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .countText(expanded ? "5 家" : "3 家")
            .columns("公司", "状态")
            .search(
                new CompanyRailContentV1.SearchV1(
                    "search",
                    "",
                    "搜索公司 / 行业 / 势力",
                    "查找",
                    true,
                    events::incrementAndGet,
                    changed::add,
                    changed::add,
                    () -> changed.add("cancel")))
            .filters(
                Arrays.asList(
                    action("faction", "势力", events),
                    action("industry", "行业", events),
                    action("status", "状态", events)))
            .rows(rows)
            .emptyMessage("没有符合当前搜索与筛选条件的公司");
    if (expanded) {
      builder
          .clearAction(
              new CompanyRailContentV1.ActionV1(
                  "clear",
                  "清除",
                  true,
                  false,
                  CompanyRailContentV1.ToneV1.INFO,
                  events::incrementAndGet))
          .pager(
              new CompanyRailContentV1.PagerV1(
                  "1/2", true, true, events::incrementAndGet, events::incrementAndGet));
    }
    return builder.build();
  }

  private static CompanyRailContentV1.SearchV1 search(AtomicInteger events) {
    return new CompanyRailContentV1.SearchV1(
        "search",
        "",
        "搜索",
        "查找",
        true,
        events::incrementAndGet,
        ignored -> events.incrementAndGet(),
        ignored -> events.incrementAndGet(),
        CompanyRailViewTest::noOp);
  }

  private static CompanyRailContentV1.RowV1 row(
      String id,
      String name,
      String status,
      CompanyRailContentV1.ToneV1 tone,
      boolean selected,
      AtomicInteger events) {
    return new CompanyRailContentV1.RowV1(
        id, name, status, tone, selected, events::incrementAndGet);
  }

  private static CompanyRailContentV1.ActionV1 action(
      String id, String label, AtomicInteger events) {
    return new CompanyRailContentV1.ActionV1(
        id, label, true, false, CompanyRailContentV1.ToneV1.MUTED, events::incrementAndGet);
  }

  private static UiFrameworkTestSupport.RecordingRenderContext context() {
    return new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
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

  private static void noOp() {
    return;
  }

  /** 与游戏键码解耦的测试字符键。 */
  private static final class KeyboardCodes {
    private static final int A = 65;
  }
}
