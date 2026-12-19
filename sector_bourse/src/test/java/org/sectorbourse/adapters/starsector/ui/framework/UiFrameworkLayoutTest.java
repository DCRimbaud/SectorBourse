/*
 * 职责：保护约束布局、溢出收缩、宽高比、Grid 容量、ScrollView 裁剪和重复布局确定性。
 * 关键不变量：子 bounds 不越父内容区、无负尺寸、正常流式子节点不重叠。
 * 失败诊断：优先检查 MeasureSpec 优先级、min/max 裁剪、gap 收缩和内容区坐标换算。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class UiFrameworkLayoutTest {
  @Test
  void rowHonorsPaddingGapFixedWeightAndNonOverlap() {
    Space fixed = new Space(40, 20);
    Space flexible = new Space(UiStyle.weight(1f).minWidth(30));
    Row row = new Row(UiStyle.of().padding(10).gap(5), fixed, flexible);

    MeasureResult measured = layoutRoot(row, 200, 80, false);

    assertEquals(200, measured.width());
    assertEquals(40, measured.height());
    assertEquals(UiRect.of(10f, 10f, 40f, 20f), fixed.bounds());
    assertEquals(UiRect.of(55f, 10f, 135f, 0f), flexible.bounds());
    assertFalse(fixed.bounds().intersects(flexible.bounds()));
    assertInside(row.bounds().inset(10f), fixed, flexible);
  }

  @Test
  void columnWeightRespectsMainAxisMinMaxAndPadding() {
    Space fixed = new Space(UiStyle.fixed(30, 30).fillWidth(true));
    Space bounded = new Space(UiStyle.weight(1f).minHeight(50).maxHeight(100).fillWidth(true));
    Column column = new Column(UiStyle.of().padding(10).gap(5), fixed, bounded);

    MeasureResult measured = layoutRoot(column, 200, 300, true);

    assertEquals(UiRect.of(10f, 10f, 30f, 30f), fixed.bounds());
    assertEquals(UiRect.of(10f, 45f, 180f, 100f), bounded.bounds());
    assertInside(column.bounds().inset(10f), fixed, bounded);
    assertEquals(300, measured.height());
  }

  @Test
  void fixedMainAxisOverflowShrinksLaterChildrenInsideContent() {
    Space first = new Space(80, 10);
    Space second = new Space(80, 10);
    Row row = new Row(first, second);

    MeasureResult measured = layoutRoot(row, 100, 20, true);

    assertEquals(100, measured.width());
    assertEquals(UiRect.of(0f, 0f, 80f, 10f), first.bounds());
    assertEquals(UiRect.of(80f, 0f, 20f, 10f), second.bounds());
    assertFalse(first.bounds().intersects(second.bounds()));
    assertInside(row.bounds(), first, second);

    Space top = new Space(10, 60);
    Space bottom = new Space(10, 60);
    Column column = new Column(top, bottom);
    layoutRoot(column, 20, 100, true);
    assertEquals(UiRect.of(0f, 0f, 10f, 60f), top.bounds());
    assertEquals(UiRect.of(0f, 60f, 10f, 40f), bottom.bounds());
    assertInside(column.bounds(), top, bottom);

    Space minimumFirst = new Space(UiStyle.weight(1f).minWidth(80));
    Space minimumSecond = new Space(UiStyle.weight(1f).minWidth(80));
    Row minimumRow = new Row(minimumFirst, minimumSecond);
    layoutRoot(minimumRow, 100, 20, true);
    assertInside(minimumRow.bounds(), minimumFirst, minimumSecond);
    assertEquals(100f, minimumFirst.bounds().width() + minimumSecond.bounds().width());
  }

  @Test
  void containerMinMaxAndCrossAxisMaxApplyDuringMeasure() {
    UiFrameworkTestSupport.NaturalNode child =
        new UiFrameworkTestSupport.NaturalNode(UiStyle.of().maxHeight(20), 100, 30);
    Row row = new Row(UiStyle.of().maxWidth(80), child);

    MeasureResult measured = row.measure(MeasureSpec.atMost(200), MeasureSpec.atMost(200));
    UiRoot root = new UiRoot(row);
    root.layout(UiRect.viewport(measured.width(), measured.height()));

    assertEquals(80, measured.width());
    assertEquals(20, measured.height());
    assertEquals(UiRect.of(0f, 0f, 80f, 20f), child.bounds());
    assertEquals(200, row.measure(MeasureSpec.exactly(200), MeasureSpec.atMost(200)).width());

    Row minimum = new Row(UiStyle.of().minWidth(120), new Space(UiStyle.weight(1f)));
    assertEquals(
        120, minimum.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified()).width());
    Column maximumHeight = new Column(UiStyle.of().maxHeight(40), new Space(10, 100));
    assertEquals(
        40, maximumHeight.measure(MeasureSpec.atMost(100), MeasureSpec.atMost(100)).height());
  }

  @Test
  void aspectRatioDerivesOneAxisAndContainerUsesIt() {
    Space widthPinned = new Space(UiStyle.of().width(40).aspectRatio(2f));
    MeasureResult widthResult =
        widthPinned.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified());
    assertEquals(40, widthResult.width());
    assertEquals(20, widthResult.height());

    Space heightPinned = new Space(UiStyle.of().height(30).aspectRatio(2f));
    MeasureResult heightResult =
        heightPinned.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified());
    assertEquals(60, heightResult.width());
    assertEquals(30, heightResult.height());

    Row container = new Row(UiStyle.of().width(100).aspectRatio(2f), new Space(100, 0));
    MeasureResult containerResult =
        container.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified());
    assertEquals(100, containerResult.width());
    assertEquals(50, containerResult.height());

    Row maxClamped = new Row(UiStyle.of().aspectRatio(2f).maxWidth(80), new Space(100, 0));
    MeasureResult maxClampedResult =
        maxClamped.measure(MeasureSpec.atMost(100), MeasureSpec.atMost(100));
    assertEquals(80, maxClampedResult.width());
    assertEquals(40, maxClampedResult.height());

    Column heightPrimary = new Column(UiStyle.of().aspectRatio(2f), new Space(0, 30));
    MeasureResult heightPrimaryResult =
        heightPrimary.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified());
    assertEquals(60, heightPrimaryResult.width());
    assertEquals(30, heightPrimaryResult.height());
  }

  @Test
  void repeatedRootLayoutIsDeterministicAndDoesNotAccumulateOffsets() {
    Space fixed = new Space(40, 10);
    Space flexible = new Space(UiStyle.weight(1f));
    Row row = new Row(UiStyle.of().padding(8).gap(4), fixed, flexible);
    UiRoot root = new UiRoot(row);
    MeasureResult measured = root.measure(MeasureSpec.exactly(200), MeasureSpec.exactly(80));

    root.layout(UiRect.viewport(measured.width(), measured.height()));
    UiRect firstFixed = fixed.bounds();
    UiRect firstFlexible = flexible.bounds();
    root.layout(UiRect.viewport(measured.width(), measured.height()));

    assertEquals(firstFixed, fixed.bounds());
    assertEquals(firstFlexible, flexible.bounds());
  }

  @Test
  void gridFixedTracksOverflowAndCapacityAreExplicit() {
    Space a = new Space();
    Space b = new Space();
    Grid grid =
        new Grid(
            UiStyle.of(),
            Arrays.asList(GridTrack.fixed(80), GridTrack.fixed(80)),
            Arrays.asList(GridTrack.fixed(20)),
            a,
            b);
    layoutRoot(grid, 100, 20, true);

    assertEquals(UiRect.of(0f, 0f, 80f, 20f), a.bounds());
    assertEquals(UiRect.of(80f, 0f, 20f, 20f), b.bounds());
    assertInside(grid.bounds(), a, b);

    assertThrows(IllegalArgumentException.class, () -> new Grid(1, 1, new Space(), new Space()));
    Grid full = new Grid(1, 1, new Space());
    assertThrows(IllegalStateException.class, () -> full.addChild(new Space()));
  }

  @Test
  void stackKeepsLayersInsideAssignedBounds() {
    Space background = new Space(200, 100);
    Space foreground = new Space(40, 20);
    Stack stack = new Stack(UiStyle.of().padding(5), background, foreground);
    layoutRoot(stack, 200, 100, true);

    assertInside(stack.bounds().inset(5f), background, foreground);
    assertEquals(40f, foreground.bounds().width());
  }

  @Test
  void scrollViewOwnsOneChildAndSeparatesViewportContentAndClip() {
    Column content = new Column(UiStyle.of().gap(0), new Space(100, 60), new Space(100, 80));
    ScrollView scroll = new ScrollView(content);
    UiRoot root = new UiRoot(scroll);
    MeasureResult measured = root.measure(MeasureSpec.exactly(100), MeasureSpec.exactly(50));
    root.layout(UiRect.viewport(measured.width(), measured.height()));

    assertEquals(140, scroll.contentHeight());
    assertEquals(140f, scroll.contentBounds().height());
    assertEquals(100f, scroll.viewportBounds().width());
    assertEquals(50f, scroll.contentViewport().height());
    assertThrows(IllegalStateException.class, () -> scroll.addChild(new Space()));
    assertThrows(IllegalStateException.class, () -> scroll.removeChild(content));

    scroll.scrollTo(1000);
    assertEquals(90, scroll.scrollY());
    assertEquals(-90f, content.bounds().y());
    assertTrue(scroll.hitTest(50f, 10f) != null);
    assertFalse(scroll.contentViewport().contains(50f, 50f));
    assertEquals(null, scroll.hitTest(50f, 50f));

    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(context);
    assertEquals(1, context.pushedClips().size());
    assertEquals(scroll.contentViewport(), context.pushedClips().get(0));
    assertEquals(1, context.popCount());
  }

  @Test
  void viewportChangesKeepConstrainedTreeInsideDifferentContentBoxes() {
    int[][] viewports = {{1280, 720}, {1920, 1080}, {2560, 1440}};
    for (int[] viewport : viewports) {
      Row row =
          new Row(
              UiStyle.of().padding(12).gap(8),
              new Space(280, 0),
              new Space(UiStyle.weight(1f).minWidth(320)),
              new Space(340, 0));
      layoutRoot(row, viewport[0], viewport[1], true);
      assertInside(row.bounds().inset(12f), children(row));
      assertEquals(viewport[0], Math.round(row.bounds().width()));
      assertEquals(viewport[1], Math.round(row.bounds().height()));
    }
  }

  private static MeasureResult layoutRoot(UiNode node, int width, int height, boolean exactHeight) {
    UiRoot root = new UiRoot(node);
    MeasureResult measured =
        root.measure(
            MeasureSpec.exactly(width),
            exactHeight ? MeasureSpec.exactly(height) : MeasureSpec.atMost(height));
    root.layout(UiRect.viewport(measured.width(), measured.height()));
    return measured;
  }

  private static void assertInside(UiRect container, UiNode... nodes) {
    for (UiNode node : nodes) {
      UiRect bounds = node.bounds();
      assertTrue(bounds.width() >= 0f);
      assertTrue(bounds.height() >= 0f);
      assertTrue(bounds.x() >= container.x());
      assertTrue(bounds.y() >= container.y());
      assertTrue(bounds.right() <= container.right());
      assertTrue(bounds.bottom() <= container.bottom());
    }
  }

  private static UiNode[] children(UiContainer container) {
    return container.children().toArray(new UiNode[container.children().size()]);
  }
}
