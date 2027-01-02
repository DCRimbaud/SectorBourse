/*
 * 测试职责：验证共享 Text、Button、Tabs、Table、导航行和 HeaderView 的测量、命中与绘制契约。
 * 边界：不启动游戏、不加载宿主字体或纹理；使用确定性记录上下文验证节点行为。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class UiComponentKitTest {
  @Test
  void textUsesMeasuredWrappingAndDrawsExactlyMeasuredLines() {
    Text text =
        new Text(
            UiStyle.fixed(72, 60),
            "星区交易所今天开盘交易",
            UiTextStyle.singleLine("test", 16).wrap(true, 3).ellipsize(false),
            0xffffffff,
            1f);
    UiRoot root = new UiRoot(text);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(72f, 60f), context);
    root.paint(context);

    assertEquals(3, text.textLayout().lines().size());
    assertFalse(text.textLayout().truncated());
    assertEquals(text.textLayout().lines().size(), context.texts().size());
    assertTrue(text.textLayout().height() <= 48);
  }

  @Test
  void textLayoutReservesRealVisualLineHeightAndCentersInsideStretchedBounds() {
    Text text =
        new Text(
            UiStyle.of().fillWidth(true).fillHeight(true),
            "铁矿石",
            UiTextStyle.singleLine("default20bold", 12).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            1f);
    UiRoot root = new UiRoot(text);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(200f, 60f), context);
    root.paint(context);

    assertEquals(24, text.textLayout().lineHeight());
    assertEquals(24f, text.textLayout().height());
    assertEquals(1, context.textBounds().size());
    UiRect drawn = context.textBounds().get(0);
    assertEquals(24f, drawn.height());
    assertEquals(18f, drawn.y(), 0.01f);
  }

  @Test
  void textLayoutUsesEffectiveLineHeightForEveryWrappedLineAndGap() {
    Text text =
        new Text(
            UiStyle.of().fillWidth(true),
            "星区交易所",
            UiTextStyle.singleLine("default20bold", 12).wrap(true, 3).ellipsize(false).lineGap(3),
            0xffffffff,
            1f);
    UiRoot root = new UiRoot(text);

    root.layout(
        UiRect.viewport(20f, 200f),
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults()));

    assertEquals(3, text.textLayout().lines().size());
    assertEquals(24, text.textLayout().lineHeight());
    assertEquals(78f, text.textLayout().height());
  }

  @Test
  void logicalFontVisualLineHeightMatchesBmFontScaleRoundedUp() {
    assertEquals(18, UiLogicalFontV1.visualLineHeight("default"));
    // default11 已提升到 13px，视觉行盒按 18/15 向上取整为 16px，不能再沿用旧的 14px。
    assertEquals(16, UiLogicalFontV1.visualLineHeight("default11"));
    assertEquals(24, UiLogicalFontV1.visualLineHeight("default20bold"));
  }

  @Test
  void buttonActivatesOnlyFromPressAndReleaseInside() {
    AtomicInteger activations = new AtomicInteger();
    Button button =
        new Button(
            UiStyle.fixed(88, 30),
            "BUY",
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            value -> {
              activations.incrementAndGet();
              return true;
            });
    UiRoot root = new UiRoot(new Stack(UiStyle.fixed(100, 50), button));
    root.layout(UiRect.viewport(100f, 50f), context());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(10f, 10f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(12f, 12f, 0)));
    assertEquals(1, activations.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(10f, 10f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(95f, 45f, 0)));
    assertEquals(1, activations.get());

    button.setEnabled(false);
    assertFalse(root.dispatchInput(UiInputEventV1.pointerDown(10f, 10f, 0)));
    assertEquals(1, activations.get());
  }

  @Test
  void buttonKeepsPressThroughMoveUntilExplicitUpOrCancellation() {
    AtomicInteger activations = new AtomicInteger();
    Button button =
        new Button(
            UiStyle.fixed(88, 30),
            "BUY",
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            value -> {
              activations.incrementAndGet();
              return true;
            });
    UiRoot root = new UiRoot(new Stack(UiStyle.fixed(100, 50), button));
    root.layout(UiRect.viewport(100f, 50f), context());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 15f, 0)));
    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(22f, 15f, 0, false)));
    assertTrue(root.hasPointerCapture());
    assertTrue(button.isPressed());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(22f, 15f, 0)));
    assertEquals(1, activations.get());
    assertFalse(root.hasPointerCapture());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 15f, 0)));
    assertTrue(root.releasePointerCapture());
    assertFalse(button.isPressed());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerUp(20f, 15f, 0)));
    assertEquals(1, activations.get());
  }

  @Test
  void buttonCentersTextBlockInsidePaddedContentRegardlessOfInputAlignment() {
    Button button =
        new Button(
            UiStyle.fixed(120, 40).padding(4),
            "交易",
            UiTextStyle.singleLine("test", 16),
            0xffffffff,
            ignored -> true);
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(120f, 40f), context);
    root.paint(context);

    assertTrue(
        context.texts().get(0).startsWith("交易:UiRect(6.0,12.0,108.0,16.0):test:"),
        context.texts().get(0));
    assertTrue(context.texts().get(0).endsWith(":CENTER"));
  }

  @Test
  void selectedButtonWithoutChromeKeepsCallerSelectedTextColor() {
    int selectedTextArgb = 0xff245b8a;
    Button button =
        new Button(
            UiStyle.fixed(96, 28),
            "TAB",
            UiTextStyle.singleLine("test", 14).alignment(UiTextAlignment.CENTER),
            UiTheme.defaults().colors().text(),
            selectedTextArgb,
            ignored -> true,
            false);
    button.setSelected(true);
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(96f, 28f), context);
    root.paint(context);

    assertTrue(
        context.texts().get(0).contains(":" + Integer.toHexString(selectedTextArgb) + ":"),
        "自绘底板的选中按钮必须使用调用方传入的对比色，不能强制白字");
  }

  @Test
  void selectedButtonDelegatedToParentSkipsDuplicateChromeSurface() {
    Button button =
        new Button(
            UiStyle.fixed(96, 30),
            "TAB",
            UiTextStyle.singleLine("test", 14).alignment(UiTextAlignment.CENTER),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().inkFor(UiTheme.defaults().colors().focus()),
            ignored -> true);
    button.setSelected(true);
    button.setSelectionFillSuppressed(true);
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(96f, 30f), context);
    root.paint(context);

    // 父级滑动高亮已经提供选中装甲底板时，子按钮不得再铺第二块多边形，否则缩放会露出双线框。
    assertTrue(context.chamferedFillBounds().isEmpty());
    int expectedInk = UiTheme.defaults().colors().inkFor(UiTheme.defaults().colors().focus());
    assertTrue(
        context.texts().get(0).contains(":" + Integer.toHexString(expectedInk) + ":"),
        context.texts().get(0));
  }

  @Test
  void standaloneButtonPaintsSolidArmorBandsInsteadOfSingleFlatOutline() {
    Button button =
        new Button(
            UiStyle.fixed(110, 32),
            "BUY",
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(110f, 32f), context);
    root.paint(context);

    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
  }

  @Test
  void readOnlyPillUsesSolidArmorBandsAndContrastSafeInk() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int tone = colors.positive();
    UiPillV1 pill = new UiPillV1("多头", tone, false);
    UiRoot root = new UiRoot(pill);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(72f, UiPillV1.DEFAULT_HEIGHT), context);
    root.paint(context);

    int face = TradingWorkstationPaletteV1.mixRgb(colors.surface(), tone, 0.12f);
    int expectedInk = colors.readableText(tone, face);
    assertEquals(4, context.chamferedFillBounds().size());
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(
        context.texts().get(0).contains(":" + Integer.toHexString(expectedInk) + ":"),
        context.texts().get(0));
    Text label = (Text) pill.children().get(0);
    UiRect safe = UiRoundedGlassPaintV1.panelTextSafeBounds(pill.bounds());
    float glyphTop = (pill.bounds().height() - label.textLayout().lineHeight()) * 0.5f;
    assertTrue(label.bounds().x() >= safe.x(), label.bounds() + " vs " + safe);
    assertTrue(label.bounds().right() <= safe.right(), label.bounds() + " vs " + safe);
    assertTrue(
        glyphTop >= safe.y() && glyphTop + label.textLayout().lineHeight() <= safe.bottom(),
        "pill glyph line box must remain inside armor face: "
            + glyphTop
            + "+"
            + label.textLayout().lineHeight()
            + " vs "
            + safe);
  }

  @Test
  void fixedHeightButtonKeepsFullVerticalClipForNativeBitmapFontInk() {
    Button button =
        new Button(
            UiStyle.fixed(88, 24).padding(6),
            "日K",
            UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            ignored -> true);
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(88f, 24f), context);
    root.paint(context);

    boolean fullHeightClip = false;
    for (UiRect clip : context.pushedClips()) {
      if (clip.equals(UiRect.hostBounds(6f, 0f, 76f, 24f))) {
        fullHeightClip = true;
        break;
      }
    }
    assertTrue(fullHeightClip);
    assertTrue(
        context.texts().get(0).contains("UiRect(6.0,3.0,76.0,18.0)"), context.texts().get(0));
  }

  @Test
  void buttonClickEmitsShortPaintPulseWithoutChangingBoundsOrLayout() {
    AtomicInteger activations = new AtomicInteger();
    Button button =
        new Button(
            UiStyle.fixed(96, 32),
            "BUY",
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            UiTheme.defaults().colors().positive(),
            UiTheme.defaults().colors().positive(),
            value -> {
              activations.incrementAndGet();
              return true;
            });
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext idle = context();
    root.layout(UiRect.viewport(96f, 32f), idle);
    root.paint(idle);
    UiRect before = button.bounds();

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 16f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 16f, 0)));
    assertEquals(1, activations.get());
    UiFrameworkTestSupport.RecordingRenderContext pulse =
        new UiFrameworkTestSupport.RecordingRenderContext(
            UiTheme.defaults(), System.nanoTime() + 60_000_000L);
    root.paint(pulse);

    assertEquals(before, button.bounds());
    assertTrue(pulse.fills().size() > idle.fills().size());
  }

  @Test
  void tabsUseEqualHitRegionsAndReportOnlyRealChanges() {
    AtomicInteger selected = new AtomicInteger(-1);
    Tabs tabs =
        new Tabs(
            UiStyle.fixed(300, 30),
            Arrays.asList("OVERVIEW", "FINANCIALS", "NEWS"),
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            0xff8899aa,
            selected::set);
    UiRoot root = new UiRoot(tabs);
    root.layout(UiRect.viewport(300f, 30f), context());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(220f, 15f, 0)));
    assertEquals(2, tabs.selectedIndex());
    assertEquals(2, selected.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(225f, 15f, 0)));
    assertEquals(2, tabs.selectedIndex());
    assertEquals(2, selected.get());
  }

  @Test
  void tabsRestoreAndKeyboardTraversalKeepSelectionBounded() {
    AtomicInteger selected = new AtomicInteger(Integer.MIN_VALUE);
    Tabs tabs =
        new Tabs(
            UiStyle.fixed(300, 30),
            Arrays.asList("OVERVIEW", "OPERATIONS", "FINANCIALS", "OWNERSHIP", "NEWS"),
            UiTextStyle.singleLine("test", 16).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            0xff8899aa,
            3,
            selected::set);
    UiRoot root = new UiRoot(tabs);
    root.layout(UiRect.viewport(300f, 30f), context());
    root.requestFocus(tabs);

    assertEquals(3, tabs.selectedIndex());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(4, tabs.selectedIndex());
    assertEquals(4, selected.get());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(4, tabs.selectedIndex());
  }

  @Test
  void fiveCompactTabsAllPaintInsideTheirOwnCells() {
    Tabs tabs =
        new Tabs(
            UiStyle.fixed(500, 34).padding(4),
            Arrays.asList("Overview", "Operations", "Financials", "Ownership", "News"),
            UiTextStyle.singleLine("test", 16)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            0xffffffff,
            0xff8899aa,
            index -> assertEquals(0, index));
    UiRoot root = new UiRoot(tabs);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(500f, 34f), context);
    root.paint(context);

    assertEquals(5, context.texts().size());
  }

  @Test
  void watchlistToggleViewPaintsAndActivatesSharedPlusMinusButtons() {
    AtomicInteger plusActivations = new AtomicInteger();
    AtomicInteger minusActivations = new AtomicInteger();
    WatchlistToggleViewV1 view =
        new WatchlistToggleViewV1(
            100,
            60,
            Arrays.asList(
                new WatchlistToggleViewV1.Item(
                    "plus",
                    4,
                    4,
                    20,
                    21,
                    GlyphButton.Kind.PLUS,
                    0xff44ccff,
                    true,
                    plusActivations::incrementAndGet),
                new WatchlistToggleViewV1.Item(
                    "minus",
                    4,
                    28,
                    20,
                    21,
                    GlyphButton.Kind.MINUS,
                    0xffff6688,
                    true,
                    minusActivations::incrementAndGet)));
    UiRoot root = new UiRoot(view);
    for (GlyphButton button : view.buttons()) {
      root.registerFocusTarget(button);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(100f, 60f), context);
    root.paint(context);

    assertEquals(3, context.fills().size());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(14f, 14f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(14f, 14f, 0)));
    assertEquals(1, plusActivations.get());
    assertEquals(0, minusActivations.get());
    assertEquals(GlyphButton.Kind.PLUS, view.button("plus").kind());
    assertEquals(GlyphButton.Kind.MINUS, view.button("minus").kind());
  }

  @Test
  void tradingNavigationUsesOneMeasuredRowAndSeparatesTrailingActions() {
    AtomicInteger activations = new AtomicInteger();
    TradingNavigationViewV1 view =
        new TradingNavigationViewV1(
            900,
            32,
            Arrays.asList(
                new TradingNavigationViewV1.Item(
                    "trade", "交易", true, false, activations::incrementAndGet),
                new TradingNavigationViewV1.Item(
                    "markets", "行情", true, false, activations::incrementAndGet),
                new TradingNavigationViewV1.Item(
                    "orders", "订单", true, false, activations::incrementAndGet),
                new TradingNavigationViewV1.Item(
                    "account", "账户", true, false, activations::incrementAndGet),
                new TradingNavigationViewV1.Item(
                    "company", "公司", true, true, activations::incrementAndGet)),
            new TradingNavigationViewV1.Item(
                "diagnostics", "诊断", true, false, activations::incrementAndGet),
            new TradingNavigationViewV1.Item(
                "inspector", "详情 >", true, false, activations::incrementAndGet),
            "本周广度 1 涨 / 1 跌 / 0 平");
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(900f, 32f), context);
    root.paint(context);

    List<Button> primary = view.primaryButtons();
    for (int index = 0; index < primary.size(); index++) {
      assertTrue(primary.get(index).bounds().isPositive());
      if (index > 0) {
        assertTrue(primary.get(index - 1).bounds().right() <= primary.get(index).bounds().x());
      }
    }
    Button diagnostics = view.button("diagnostics");
    Button inspector = view.button("inspector");
    assertTrue(primary.get(primary.size() - 1).bounds().right() <= inspector.bounds().x());
    assertTrue(inspector.bounds().right() <= diagnostics.bounds().x());
    assertEquals("本周广度 1 涨 / 1 跌 / 0 平", view.status());

    Button trade = view.button("trade");
    float centerX = trade.bounds().x() + trade.bounds().width() * 0.5f;
    float centerY = trade.bounds().y() + trade.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(centerX, centerY, 0)));
    assertEquals(1, activations.get());
  }

  @Test
  void navigationStatusWrapsWholeItemsAndShowsExplicitOverflowWhenNarrow() {
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    List<String> sectors =
        Arrays.asList(
            "农业 +0.06%",
            "水产 -0.12%",
            "采矿 +0.70%",
            "精炼 +0.20%",
            "能源加工 +0.31%",
            "重工业 -0.44%",
            "消费品 +0.18%",
            "商业服务 -0.05%",
            "物流 +0.22%",
            "防务 +1.40%",
            "人口 -0.08%",
            "行星基础设施 +0.11%",
            "生命科学 -0.27%",
            "科研服务 +0.35%");
    String raw = TradingNavigationViewV1.joinStatusItems(sectors);

    String wrapped = TradingNavigationViewV1.wrapStatusItems(raw, 480, 4, context);
    String[] lines = wrapped.split("\n", -1);
    assertTrue(lines.length <= 4);
    assertEquals(String.join("   ", sectors), wrapped.replace("\n", "   "));
    for (String line : lines) {
      assertTrue(context.textWidth(line, "default") <= 480f);
    }

    String narrow = TradingNavigationViewV1.wrapStatusItems(raw, 240, 4, context);
    String[] narrowLines = narrow.split("\n", -1);
    assertEquals(4, narrowLines.length);
    assertTrue(narrowLines[3].matches(".*\\+\\d+$"));
    for (String line : narrowLines) {
      assertTrue(context.textWidth(line, "default") <= 240f);
    }
  }

  @Test
  void sectorBreadthTableUsesConfiguredDirectionColorsWithoutOverlap() {
    UiTheme.resetActiveDirectionConvention();
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    try {
      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.CHINESE, "zh-Hans");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      List<SectorBreadthTableViewV1.EntryV1> entries =
          Arrays.asList(
              new SectorBreadthTableViewV1.EntryV1(
                  "农业", "+4.97%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "水产", "-1.42%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "采矿", "+2.10%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "精炼", "-0.30%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "能源加工", "+1.22%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "重工业", "+5.08%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
              new SectorBreadthTableViewV1.EntryV1(
                  "消费品", "--", SectorBreadthTableViewV1.ToneV1.MUTED));
      SectorBreadthTableViewV1 view = new SectorBreadthTableViewV1(entries);
      UiRoot root = new UiRoot(view);

      root.layout(UiRect.viewport(420f, 40f), context);
      root.paint(context);

      assertEquals(2, view.rowCount());
      assertEquals(4, view.columnCount());
      assertEquals(14, view.children().size());
      // 16px 行槽由共享视觉行盒推导，既容纳三行又避免中英文字形顶部或底部被裁切。
      int expectedLineHeight = 16;
      assertTrue(expectedLineHeight < UiTheme.defaults().typography().tableLineHeight());
      assertEquals(colors.positive(), ((Text) view.children().get(1)).colorArgb());
      assertEquals(colors.negative(), ((Text) view.children().get(3)).colorArgb());
      assertEquals(colors.mutedText(), ((Text) view.children().get(13)).colorArgb());
      for (int index = 0; index < entries.size(); index++) {
        Text name = (Text) view.children().get(index * 2);
        Text value = (Text) view.children().get(index * 2 + 1);
        assertInside(view.bounds(), name.bounds());
        assertInside(view.bounds(), value.bounds());
        assertEquals((float) expectedLineHeight, name.bounds().height(), 0.001f);
        assertEquals((float) expectedLineHeight, value.bounds().height(), 0.001f);
        assertTrue(name.bounds().right() <= value.bounds().x());
        assertEquals(entries.get(index).name(), name.text());
        assertEquals(entries.get(index).value(), value.text());
      }

      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.INTERNATIONAL, "en-US");
      SectorBreadthTableViewV1 swapped = new SectorBreadthTableViewV1(entries);
      UiTheme.Colors international = UiTheme.defaults().colors();
      assertTrue(international.positive() != colors.positive());
      assertEquals(international.positive(), ((Text) swapped.children().get(1)).colorArgb());
      assertEquals(international.negative(), ((Text) swapped.children().get(3)).colorArgb());
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  private static void assertInside(UiRect outer, UiRect inner) {
    assertTrue(inner.x() >= outer.x());
    assertTrue(inner.y() >= outer.y());
    assertTrue(inner.right() <= outer.right());
    assertTrue(inner.bottom() <= outer.bottom());
  }

  @Test
  void companyResearchSharesTabsScrollTableAndPagerInOneTree() {
    AtomicInteger selectedTab = new AtomicInteger(-1);
    AtomicInteger nextPage = new AtomicInteger();
    List<CompanyResearchContentV1.RowV1> rows = new java.util.ArrayList<>();
    for (int index = 0; index < 18; index++) {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "row-" + index,
              Arrays.asList("DAY " + (124 - index), "事件 " + index, "+1.25 bp", "深锚站"),
              index % 2 == 0
                  ? CompanyResearchContentV1.ToneV1.POSITIVE
                  : CompanyResearchContentV1.ToneV1.NEGATIVE));
    }
    CompanyResearchContentV1 content =
        new CompanyResearchContentV1(
            Arrays.asList("概览", "经营资产", "财务", "股东股本", "资讯"),
            4,
            Arrays.asList(
                CompanyResearchContentV1.text(
                    CompanyResearchContentV1.TextRoleV1.SECTION,
                    CompanyResearchContentV1.ToneV1.MUTED,
                    "真实公开事件"),
                CompanyResearchContentV1.text(
                    CompanyResearchContentV1.TextRoleV1.BODY,
                    CompanyResearchContentV1.ToneV1.TEXT,
                    "这是一段用于验证公司正文长文本换行、表格与滚动边界的确定性内容。"),
                CompanyResearchContentV1.table(
                    "事件列表",
                    Arrays.asList(
                        new CompanyResearchContentV1.ColumnV1(
                            "游戏日", 0.14f, 70, UiTextAlignment.LEFT),
                        new CompanyResearchContentV1.ColumnV1(
                            "事件", 0.28f, 120, UiTextAlignment.LEFT),
                        new CompanyResearchContentV1.ColumnV1(
                            "压力", 0.18f, 90, UiTextAlignment.RIGHT),
                        new CompanyResearchContentV1.ColumnV1(
                            "市场", 0.40f, 180, UiTextAlignment.LEFT)),
                    rows)),
            new CompanyResearchContentV1.PagerV1(
                "页 1/3",
                "上一页",
                "下一页",
                false,
                true,
                () -> nextPage.get(),
                nextPage::incrementAndGet));
    CompanyResearchViewV1 view = new CompanyResearchViewV1(500, 260, content, selectedTab::set);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(500f, 260f), context);
    root.paint(context);

    assertEquals(4, view.tabs().selectedIndex());
    assertTrue(view.scrollView().viewportBounds().isPositive());
    assertTrue(view.scrollView().contentHeight() > view.scrollView().viewportBounds().height());
    assertTrue(view.previousButton().bounds().isPositive());
    assertTrue(view.nextButton().bounds().isPositive());
    assertTrue(context.texts().size() > 20);

    assertTrue(root.dispatchInput(UiInputEventV1.wheel(250f, 110f, -3f)));
    assertTrue(view.scrollView().scrollY() > 0);

    Button next = view.nextButton();
    float nextX = next.bounds().x() + next.bounds().width() * 0.5f;
    float nextY = next.bounds().y() + next.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(nextX, nextY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(nextX, nextY, 0)));
    assertEquals(1, nextPage.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(50f, 15f, 0)));
    assertEquals(0, selectedTab.get());
  }

  @Test
  void companySignalBalanceUsesTheConfiguredDirectionColors() {
    CompanyResearchContentV1 content =
        new CompanyResearchContentV1(
            Collections.singletonList("资讯"),
            0,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.signalBalance(533_500L, 43_200L)),
            null);
    CompanyResearchViewV1 view = new CompanyResearchViewV1(480, 220, content, index -> noOp());
    UiRoot root = new UiRoot(view);
    UiTheme chinese =
        UiTheme.forDirectionConvention(PriceDirectionColorConvention.CHINESE, "zh-CN");
    UiFrameworkTestSupport.RecordingRenderContext chineseContext =
        new UiFrameworkTestSupport.RecordingRenderContext(chinese);
    root.layout(UiRect.viewport(480f, 220f), chineseContext);
    root.paint(chineseContext);

    String chineseBull = Integer.toHexString(chinese.colors().positive());
    String chineseBear = Integer.toHexString(chinese.colors().negative());
    assertTrue(chineseContext.texts().stream().noneMatch(text -> text.contains("市场驱动多空 PK")));
    assertTrue(
        chineseContext.chamferedFills().stream()
            .anyMatch(
                fill -> fill.contains(":cuts=") && fill.contains(":" + chineseBull + ":0.88")));
    assertTrue(
        chineseContext.chamferedFills().stream()
            .anyMatch(
                fill -> fill.contains(":cuts=") && fill.contains(":" + chineseBear + ":0.88")));

    UiTheme international =
        UiTheme.forDirectionConvention(PriceDirectionColorConvention.INTERNATIONAL, "en-US");
    UiFrameworkTestSupport.RecordingRenderContext internationalContext =
        new UiFrameworkTestSupport.RecordingRenderContext(international);
    root.paint(internationalContext);
    assertTrue(
        internationalContext.chamferedFills().stream()
            .anyMatch(
                fill ->
                    fill.contains(":cuts=")
                        && fill.contains(
                            ":"
                                + Integer.toHexString(international.colors().positive())
                                + ":0.88")));
    assertTrue(
        internationalContext.chamferedFills().stream()
            .anyMatch(
                fill ->
                    fill.contains(":cuts=")
                        && fill.contains(
                            ":"
                                + Integer.toHexString(international.colors().negative())
                                + ":0.88")));

    TradingFormViewV1 ticket =
        new TradingFormViewV1(
            new TradingFormContentV1(
                Collections.<TradingFormContentV1.BlockV1>singletonList(
                    TradingFormContentV1.signalBalance(533_500L, 43_200L))),
            8,
            5);
    UiRoot ticketRoot = new UiRoot(ticket);
    UiFrameworkTestSupport.RecordingRenderContext ticketContext =
        new UiFrameworkTestSupport.RecordingRenderContext(chinese);
    ticketRoot.layout(UiRect.viewport(340f, 80f), ticketContext);
    ticketRoot.paint(ticketContext);
    assertTrue(
        ticketContext.chamferedFills().stream()
            .anyMatch(
                fill -> fill.contains(":cuts=") && fill.contains(":" + chineseBull + ":0.88")));
    assertTrue(
        ticketContext.chamferedFills().stream()
            .anyMatch(
                fill -> fill.contains(":cuts=") && fill.contains(":" + chineseBear + ":0.88")));
  }

  @Test
  void readOnlyDataViewSharesToolbarSelectableRowsActionsAndPager() {
    AtomicInteger selectedTab = new AtomicInteger(-1);
    AtomicInteger viewAction = new AtomicInteger();
    AtomicInteger nextPage = new AtomicInteger();
    AtomicInteger selectedRow = new AtomicInteger(-1);
    AtomicInteger disabledAction = new AtomicInteger();
    List<ReadOnlyDataContentV1.RowV1> rows = new java.util.ArrayList<>();
    for (int index = 0; index < 24; index++) {
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              "order-" + index,
              Arrays.asList("BUY", "科尔文材料 " + index, "40/100", "91.20", "ACTIVE"),
              index % 2 == 0
                  ? ReadOnlyDataContentV1.ToneV1.POSITIVE
                  : ReadOnlyDataContentV1.ToneV1.NEGATIVE));
    }
    ReadOnlyDataContentV1 content =
        new ReadOnlyDataContentV1(
            Arrays.asList("活动委托", "订单历史"),
            0,
            selectedTab::set,
            Arrays.asList(
                new ReadOnlyDataContentV1.ActionV1(
                    "view", "视图：活动 >", true, false, viewAction::incrementAndGet)),
            Arrays.asList(
                ReadOnlyDataContentV1.text(
                    ReadOnlyDataContentV1.TextRoleV1.SECTION,
                    ReadOnlyDataContentV1.ToneV1.MUTED,
                    "活动委托"),
                ReadOnlyDataContentV1.table(
                    "",
                    Arrays.asList(
                        new ReadOnlyDataContentV1.ColumnV1("方向", 0.12f, 54, UiTextAlignment.LEFT),
                        new ReadOnlyDataContentV1.ColumnV1("公司", 0.42f, 140, UiTextAlignment.LEFT),
                        new ReadOnlyDataContentV1.ColumnV1("数量", 0.16f, 64, UiTextAlignment.RIGHT),
                        new ReadOnlyDataContentV1.ColumnV1("价格", 0.14f, 60, UiTextAlignment.RIGHT),
                        new ReadOnlyDataContentV1.ColumnV1("状态", 0.16f, 64, UiTextAlignment.LEFT)),
                    rows,
                    "order-3",
                    (row, index) -> selectedRow.set(index)),
                ReadOnlyDataContentV1.actionList(
                    "撤销委托",
                    Arrays.asList(
                        new ReadOnlyDataContentV1.ActionV1(
                            "cancel",
                            "CANCEL  限价 买入 40 科尔文材料",
                            false,
                            false,
                            disabledAction::incrementAndGet)))),
            new ReadOnlyDataContentV1.PagerV1(
                "页 1/3",
                "上一页",
                "下一页",
                false,
                true,
                () -> nextPage.get(),
                nextPage::incrementAndGet));
    ReadOnlyDataViewV1 view = new ReadOnlyDataViewV1(520, 320, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(520f, 320f), context);
    root.paint(context);

    assertEquals(2, view.tabs().labels().size());
    assertEquals(24, view.tables().get(0).rows().size());
    assertEquals("order-3", view.tables().get(0).selectedRowId());
    assertTrue(view.scrollView().contentHeight() > view.scrollView().viewportBounds().height());
    assertTrue(view.action("cancel").bounds().isPositive());
    assertFalse(view.action("cancel").isEnabled());

    Button toolbar = view.toolbarButtons().get(0);
    float toolbarX = toolbar.bounds().x() + toolbar.bounds().width() * 0.5f;
    float toolbarY = toolbar.bounds().y() + toolbar.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(toolbarX, toolbarY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(toolbarX, toolbarY, 0)));
    assertEquals(1, viewAction.get());

    assertTrue(root.dispatchInput(UiInputEventV1.wheel(260f, 150f, -2f)));
    assertTrue(view.scrollView().scrollY() > 0);

    Button next = view.nextButton();
    float nextX = next.bounds().x() + next.bounds().width() * 0.5f;
    float nextY = next.bounds().y() + next.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(nextX, nextY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(nextX, nextY, 0)));
    assertEquals(1, nextPage.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(430f, 14f, 0)));
    assertEquals(1, selectedTab.get());
    assertEquals(0, disabledAction.get());
  }

  @Test
  void accountCalendarRendersThirtyRetainedDaysAndRoutesOnlyEnabledClicks() {
    AtomicInteger clickedDay = new AtomicInteger(-1);
    List<ReadOnlyDataContentV1.CalendarDayV1> days =
        new ArrayList<ReadOnlyDataContentV1.CalendarDayV1>(30);
    for (int day = 1; day <= 30; day++) {
      final int current = day;
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day,
              String.format(java.util.Locale.ROOT, "%02d\n%s", day, day == 10 ? "+120" : "--"),
              day == 10
                  ? ReadOnlyDataContentV1.ToneV1.POSITIVE
                  : ReadOnlyDataContentV1.ToneV1.MUTED,
              day <= 20,
              day == 10,
              () -> clickedDay.set(current)));
    }
    ReadOnlyDataContentV1 content =
        new ReadOnlyDataContentV1(
            Collections.emptyList(),
            0,
            null,
            Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
            Arrays.asList(
                ReadOnlyDataContentV1.text(
                    ReadOnlyDataContentV1.TextRoleV1.SECTION,
                    ReadOnlyDataContentV1.ToneV1.MUTED,
                    "206 年 3 月"),
                ReadOnlyDataContentV1.calendar("", days)),
            null);
    ReadOnlyDataViewV1 view = new ReadOnlyDataViewV1(700, 430, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(700f, 430f), context);
    root.paint(context);

    assertEquals(30, view.calendarButtons().size());
    assertTrue(view.calendarButtons().get(0).isEnabled());
    assertTrue(view.calendarButtons().get(9).isSelected());
    assertFalse(view.calendarButtons().get(29).isEnabled());
    Button fifth = view.calendarButtons().get(4);
    float x = fifth.bounds().x() + fifth.bounds().width() * 0.5f;
    float y = fifth.bounds().y() + fifth.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
    assertEquals(5, clickedDay.get());

    Button disabled = view.calendarButtons().get(29);
    float disabledX = disabled.bounds().x() + disabled.bounds().width() * 0.5f;
    float disabledY = disabled.bounds().y() + disabled.bounds().height() * 0.5f;
    root.dispatchInput(UiInputEventV1.pointerDown(disabledX, disabledY, 0));
    root.dispatchInput(UiInputEventV1.pointerUp(disabledX, disabledY, 0));
    assertEquals(5, clickedDay.get());
  }

  @Test
  void tradingSliderSnapsCapturesPointerAndSupportsKeyboardAndDisabledState() {
    List<String> changes = new ArrayList<String>();
    TradingSliderV1 slider =
        new TradingSliderV1(
            UiStyle.fixed(120, 24),
            0,
            100,
            10,
            50,
            new int[] {0, 50, 100},
            0xff44ccff,
            0xff445566,
            0xffffffff,
            true,
            (value, committed) -> changes.add(value + ":" + committed));
    UiRoot root = new UiRoot(slider);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(120f, 24f), context);
    root.paint(context);

    assertFalse(context.fills().isEmpty());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 12f, 0)));
    assertEquals(10, slider.value());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(110f, 12f, 0)));
    assertEquals(100, slider.value());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(80f, 12f, 0)));
    assertEquals(70, slider.value());
    assertEquals(Arrays.asList("10:false", "100:false", "70:true"), changes);

    root.requestFocus(slider);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(80, slider.value());
    assertEquals("80:true", changes.get(changes.size() - 1));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_HOME, 0)));
    assertEquals(0, slider.value());
    slider.setEnabled(false);
    assertFalse(root.dispatchInput(UiInputEventV1.pointerDown(20f, 12f, 0)));
    assertFalse(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
  }

  @Test
  void tradingSliderCompletesDragWhenPointerUpWasLost() {
    List<String> changes = new ArrayList<String>();
    TradingSliderV1 slider =
        new TradingSliderV1(
            UiStyle.fixed(120, 24),
            0,
            100,
            10,
            20,
            new int[] {0, 50, 100},
            0xff44ccff,
            0xff445566,
            0xffffffff,
            true,
            (value, committed) -> changes.add(value + ":" + committed));
    UiRoot root = new UiRoot(slider);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(120f, 24f), context);
    root.paint(context);

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 12f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(80f, 12f, 0, false)));
    assertFalse(slider.isDragging());
    assertEquals("70:true", changes.get(changes.size() - 1));

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(80f, 12f, 0)));
    assertTrue(slider.isDragging());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(80f, 12f, 0)));
    assertFalse(slider.isDragging());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(30f, 12f, 0)));
    assertTrue(slider.isDragging());
    assertTrue(root.releasePointerCapture());
    assertFalse(slider.isDragging());
    assertEquals("20:true", changes.get(changes.size() - 1));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(80f, 12f, 0)));
    assertTrue(slider.isDragging());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(80f, 12f, 0)));
    assertFalse(slider.isDragging());
  }

  @Test
  void pointerMoveWithHardwareUpPreservesPendingButtonClickUntilUp() {
    AtomicInteger activations = new AtomicInteger();
    Button button =
        new Button(
            UiStyle.fixed(96, 32),
            "BUY",
            UiTextStyle.singleLine("test", 14).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            ignored -> {
              activations.incrementAndGet();
              return true;
            });
    UiRoot root = new UiRoot(button);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(96f, 32f), context);

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 16f, 0)));
    assertTrue(button.isPressed());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(30f, 16f, 0, false)));
    assertTrue(root.hasPointerCapture());
    assertTrue(button.isPressed());
    assertEquals(0, activations.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(30f, 16f, 0)));
    assertFalse(button.isPressed());
    assertEquals(1, activations.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 16f, 0)));
    assertTrue(root.releasePointerCapture());
    assertFalse(button.isPressed());
    assertEquals(1, activations.get());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 16f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 16f, 0)));
    assertEquals(2, activations.get());

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 16f, 0)));
    assertFalse(root.dispatchInput(UiInputEventV1.pointerMove(140f, 16f, 0, false)));
    assertTrue(button.isPressed());
    assertTrue(root.hasPointerCapture());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(140f, 16f, 0)));
    assertFalse(button.isPressed());
    assertFalse(root.hasPointerCapture());
    assertEquals(2, activations.get());

    AtomicInteger glyphActivations = new AtomicInteger();
    GlyphButton glyph =
        new GlyphButton(
            "plus",
            24,
            24,
            GlyphButton.Kind.PLUS,
            0xffffffff,
            1f,
            1.8f,
            glyphActivations::incrementAndGet);
    UiRoot glyphRoot = new UiRoot(glyph);
    glyphRoot.layout(UiRect.viewport(24f, 24f), context);
    assertTrue(glyphRoot.dispatchInput(UiInputEventV1.pointerDown(12f, 12f, 0)));
    assertTrue(glyph.isPressed());
    assertFalse(glyphRoot.dispatchInput(UiInputEventV1.pointerMove(12f, 12f, 0, false)));
    assertTrue(glyphRoot.hasPointerCapture());
    assertTrue(glyph.isPressed());
    assertTrue(glyphRoot.dispatchInput(UiInputEventV1.pointerUp(12f, 12f, 0)));
    assertEquals(1, glyphActivations.get());
    assertTrue(glyphRoot.dispatchInput(UiInputEventV1.pointerDown(12f, 12f, 0)));
    assertTrue(glyphRoot.releasePointerCapture());
    assertFalse(glyph.isPressed());
    assertEquals(1, glyphActivations.get());
  }

  @Test
  void textFieldEscapeRestoresFocusBaselineAndBlankClickBlurs() {
    TextInputStateV1 state =
        new TextInputStateV1("123", 16, TextInputStateV1.ModeV1.POSITIVE_INTEGER);
    AtomicInteger cancelled = new AtomicInteger();
    List<String> changes = new ArrayList<String>();
    List<String> submissions = new ArrayList<String>();
    TradingTextFieldV1 field =
        new TradingTextFieldV1(
            UiStyle.fixed(120, 30),
            state,
            "0",
            UiTextStyle.singleLine("test", 14),
            changes::add,
            submissions::add,
            cancelled::incrementAndGet);
    Stack content = new Stack(UiStyle.fixed(220, 80), new Space(UiStyle.fixed(220, 80)), field);
    UiRoot root = new UiRoot(content);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(220f, 80f), context);

    root.requestFocus(field);
    assertTrue(field.isFocused());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_BACKSPACE, 0)));
    assertEquals("12", field.text());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals("123", field.text());
    assertEquals(1, cancelled.get());
    assertTrue(submissions.isEmpty());

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_BACKSPACE, 0)));
    assertEquals("12", field.text());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerDown(190f, 64f, 0)));
    assertFalse(field.isFocused());
    assertFalse(root.keyboardFocus() instanceof TradingTextFieldV1);
    assertTrue(root.releasePointerCapture());
  }

  @Test
  void numericModalSharesTextFieldClipboardButtonsFocusAndResidualGate() {
    PreviewClipboard clipboard = new PreviewClipboard("42");
    List<String> drafts = new ArrayList<String>();
    AtomicReference<String> submitted = new AtomicReference<String>("");
    AtomicInteger cancelled = new AtomicInteger();
    NumericInputModalV1.Content content =
        new NumericInputModalV1.Content(
            "自定义存入",
            "12.5",
            org.sectorbourse.ui.TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
            "输入金额",
            "Enter 确认 · Esc 取消",
            "清空",
            "取消",
            "确认",
            drafts::add,
            submitted::set,
            cancelled::incrementAndGet);
    NumericInputModalV1 modal = new NumericInputModalV1(400, 238, content, clipboard);
    UiRoot root = new UiRoot(new TradingModalScrimV1());
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(500f, 300f), context);
    root.openLayer(UiLayerKindV1.MODAL, modal, UiRect.hostBounds(50f, 31f, 400f, 238f), null);
    for (UiNode target : modal.focusTargets()) {
      root.registerFocusTarget(target);
    }
    root.requestFocus(modal.input());
    root.layout(UiRect.viewport(500f, 300f), context);
    root.paint(context);
    assertTrue(context.strokes().isEmpty());
    // 模态面板、输入框和三个按钮都改用实心装甲环带表达厚度，不应再出现额外的细线描边。
    assertTrue(context.chamferedStrokes().isEmpty());
    assertTrue(
        context.chamferedFillBounds().size() >= 10,
        "modal, input and buttons must paint real armor layers instead of flat strokes");

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(0, 0, '3')));
    assertEquals("12.53", modal.text());
    assertEquals("12.53", drafts.get(drafts.size() - 1));
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_A, UiInputEventV1.MODIFIER_CONTROL)));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(0, 0, '7')));
    assertEquals("7", modal.text());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_A, UiInputEventV1.MODIFIER_CONTROL)));
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_C, UiInputEventV1.MODIFIER_CONTROL)));
    assertEquals("7", clipboard.text);
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_X, UiInputEventV1.MODIFIER_CONTROL)));
    assertEquals("", modal.text());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_V, UiInputEventV1.MODIFIER_CONTROL)));
    assertEquals("7", modal.text());

    // 点击面板空白也必须被 Modal 层消费，不能回落到基础内容。
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(60f, 245f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(60f, 245f, 0)));

    Button confirm = modal.confirmButton();
    float confirmX = confirm.bounds().x() + confirm.bounds().width() * 0.5f;
    float confirmY = confirm.bounds().y() + confirm.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(confirmX, confirmY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(confirmX, confirmY, 0)));
    assertEquals("7", submitted.get());

    Button clear = modal.clearButton();
    float clearX = clear.bounds().x() + clear.bounds().width() * 0.5f;
    float clearY = clear.bounds().y() + clear.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(clearX, clearY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(clearX, clearY, 0)));
    assertEquals("", modal.text());

    Button cancel = modal.cancelButton();
    float cancelX = cancel.bounds().x() + cancel.bounds().width() * 0.5f;
    float cancelY = cancel.bounds().y() + cancel.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(cancelX, cancelY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(cancelX, cancelY, 0)));
    assertEquals(1, cancelled.get());

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals(0, root.layerCount());
  }

  @Test
  void tradingOverlayPanelDrivesModalFocusAndPopoverOutsideDismissal() {
    AtomicInteger baseActivations = new AtomicInteger();
    AtomicInteger applyActivations = new AtomicInteger();
    Button base =
        new Button(
            UiStyle.fixed(80, 28),
            "BASE",
            UiTextStyle.singleLine("test", 14).alignment(UiTextAlignment.CENTER),
            0xffffffff,
            ignored -> {
              baseActivations.incrementAndGet();
              return true;
            });
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.text(
                    TradingFormContentV1.TextRoleV1.TITLE,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "退出计划"),
                TradingFormContentV1.row(
                    32,
                    5,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "cancel",
                            "取消",
                            true,
                            false,
                            TradingFormContentV1.ToneV1.MUTED,
                            UiComponentKitTest::noOp),
                        1f,
                        72),
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "apply",
                            "创建",
                            true,
                            true,
                            TradingFormContentV1.ToneV1.ACCENT,
                            applyActivations::incrementAndGet),
                        1f,
                        72))));
    TradingOverlayPanelV1 overlay = new TradingOverlayPanelV1(300, 140, content, 10, 6);
    UiRoot root = new UiRoot(new Stack(UiStyle.fixed(500, 300), base));
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    UiRect viewport = UiRect.viewport(500f, 300f);
    root.layout(viewport, context);
    root.openLayer(UiLayerKindV1.MODAL, overlay, UiRect.hostBounds(100f, 80f, 300f, 140f), base);
    UiFrameworkTestSupport.RecordingRenderContext modalContext = context();
    root.layout(viewport, modalContext);
    root.paint(modalContext);
    assertTrue(modalContext.strokes().isEmpty());
    // 一级模态框和动作按钮现在用多层实心凸八边形构成装甲厚度，不再靠切角描边维持轮廓。
    assertTrue(
        modalContext.chamferedStrokes().isEmpty(),
        "modal and action controls must not fall back to thin outline frames");
    assertFalse(
        modalContext.chamferedFillBounds().isEmpty(),
        "modal surface must retain its layered armored fill geometry");
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    root.requestFocus(overlay.action("apply"));
    root.layout(viewport, context);
    root.paint(context);

    assertFalse(context.fills().isEmpty());
    assertTrue(overlay.action("apply").bounds().isPositive());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertEquals(1, applyActivations.get());
    assertEquals(0, baseActivations.get());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_TAB, 0)));
    assertTrue(root.keyboardFocus() != base);

    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals(0, root.layerCount());
    assertSame(base, root.keyboardFocus());

    root.openLayer(UiLayerKindV1.POPOVER, overlay, UiRect.hostBounds(100f, 80f, 300f, 140f), base);
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    root.requestFocus(overlay.action("apply"));
    root.layout(viewport, context);
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(10f, 10f, 0)));
    assertEquals(0, root.layerCount());
    assertEquals(0, baseActivations.get());
  }

  @Test
  void tradingTicketSharesScrollActionsSlidersLabelsAndPositionCard() {
    AtomicInteger buys = new AtomicInteger();
    List<String> sliderChanges = new ArrayList<String>();
    TradingFormContentV1 form =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.text(
                    "instrument",
                    TradingFormContentV1.TextRoleV1.TITLE,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "奇科莫兹托克军械集团",
                    UiTextAlignment.LEFT),
                TradingFormContentV1.row(
                    30,
                    5,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "buy",
                            "做多",
                            true,
                            true,
                            TradingFormContentV1.ToneV1.POSITIVE,
                            buys::incrementAndGet),
                        1f),
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "sell",
                            "做空",
                            false,
                            false,
                            TradingFormContentV1.ToneV1.NEGATIVE,
                            () -> buys.addAndGet(100)),
                        1f)),
                TradingFormContentV1.row(
                    28,
                    5,
                    TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "杠杆",
                        0.7f,
                        32,
                        UiTextAlignment.LEFT),
                    TradingFormContentV1.sliderCell(
                        new TradingFormContentV1.SliderSpecV1(
                            "leverage",
                            2,
                            8,
                            1,
                            4,
                            new int[] {2, 4, 6, 8},
                            TradingFormContentV1.ToneV1.ACCENT,
                            true,
                            (value, committed) -> sliderChanges.add(value + ":" + committed)),
                        2.5f,
                        80)),
                TradingFormContentV1.spacer(160),
                TradingFormContentV1.row(
                    32,
                    0,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "submit",
                            "买入 看涨",
                            true,
                            true,
                            TradingFormContentV1.ToneV1.POSITIVE,
                            () -> buys.addAndGet(10)),
                        1f))));
    TradingFormContentV1 card =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.text(
                    "position-label",
                    TradingFormContentV1.TextRoleV1.BODY,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    "多 100 股",
                    UiTextAlignment.LEFT),
                TradingFormContentV1.row(
                    28,
                    0,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "close-position",
                            "平仓",
                            true,
                            false,
                            TradingFormContentV1.ToneV1.ACCENT,
                            buys::incrementAndGet),
                        1f))));
    TradingTicketViewV1 view =
        new TradingTicketViewV1(360, 320, new TradingTicketViewV1.Content(form, card, 140));
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(360f, 320f), context);
    root.paint(context);

    assertTrue(view.scrollView().viewportBounds().isPositive());
    assertTrue(view.scrollView().contentHeight() > view.scrollView().viewportBounds().height());
    assertTrue(view.positionCard().bounds().isPositive());
    assertTrue(!context.fills().isEmpty());
    assertFalse(context.texts().isEmpty());
    assertTrue(context.chamferedFillBounds().size() >= 4, "下单票据必须先提交页面级四段装甲，而不是只画卡片级边框");
    assertEquals(view.bounds(), context.chamferedFillBounds().get(0), "下单票据最外层轮廓必须与宿主检查器使用同一矩形");
    assertTrue(
        context.chamferedFillBounds().get(0).width() - context.chamferedFillBounds().get(3).width()
            > 10f,
        "一级票据装甲应包含 5.6px 环带；卡片级细框会重新造成与公司页不一致的细外框");

    Button buy = view.action("buy");
    root.requestFocus(buy);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertEquals(1, buys.get());
    assertFalse(view.action("sell").isEnabled());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerDown(250f, 70f, 0)));

    TradingSliderV1 leverage = view.slider("leverage");
    root.requestFocus(leverage);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(5, leverage.value());
    assertEquals("5:true", sliderChanges.get(sliderChanges.size() - 1));

    view.text("position-label").setText("多 85 股");
    assertEquals("多 85 股", view.text("position-label").text());
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(180f, 100f, -4f)));
    assertTrue(view.scrollView().scrollY() > 0);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TradingTicketViewV1(
                360,
                320,
                new TradingTicketViewV1.Content(
                    new TradingFormContentV1(
                        Collections.<TradingFormContentV1.BlockV1>singletonList(
                            TradingFormContentV1.row(
                                28,
                                0,
                                TradingFormContentV1.buttonCell(
                                    new TradingFormContentV1.ActionV1(
                                        "duplicate",
                                        "A",
                                        true,
                                        false,
                                        TradingFormContentV1.ToneV1.TEXT,
                                        UiComponentKitTest::noOp),
                                    1f)))),
                    new TradingFormContentV1(
                        Collections.<TradingFormContentV1.BlockV1>singletonList(
                            TradingFormContentV1.row(
                                28,
                                0,
                                TradingFormContentV1.buttonCell(
                                    new TradingFormContentV1.ActionV1(
                                        "duplicate",
                                        "B",
                                        true,
                                        false,
                                        TradingFormContentV1.ToneV1.TEXT,
                                        UiComponentKitTest::noOp),
                                    1f)))),
                    100)));
  }

  @Test
  @SuppressFBWarnings(
      value = "SIC_INNER_SHOULD_BE_STATIC_ANON",
      justification =
          "The test callback captures local assertions without escaping the test method.")
  void inlineFormTextFieldFocusesTypesPastesSubmitsAndCancelsInsideSharedPanel() {
    PreviewClipboard clipboard = new PreviewClipboard("250");
    AtomicReference<String> changed = new AtomicReference<String>("");
    AtomicReference<String> submitted = new AtomicReference<String>("");
    AtomicInteger cancelled = new AtomicInteger();
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Collections.<TradingFormContentV1.BlockV1>singletonList(
                TradingFormContentV1.row(
                    32,
                    0,
                    TradingFormContentV1.textFieldCell(
                        new TradingFormContentV1.TextInputSpecV1(
                            "quantity",
                            "100",
                            "0",
                            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                            true,
                            new TradingFormContentV1.TextInputListenerV1() {
                              @Override
                              public void changed(String value) {
                                changed.set(value);
                              }

                              @Override
                              public void submitted(String value) {
                                submitted.set(value);
                              }

                              @Override
                              public void cancelled() {
                                cancelled.incrementAndGet();
                              }
                            },
                            clipboard),
                        1f,
                        120))));
    TradingPanelViewV1 panel = new TradingPanelViewV1(320, 84, content, 8, 4);
    UiRoot root = new UiRoot(panel);
    for (UiNode target : panel.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(320f, 84f), context);
    root.paint(context);

    TradingTextFieldV1 field = panel.textField("quantity");
    assertTrue(context.chamferedFillBounds().size() >= 4, "共享交易面板必须先提交页面级四段装甲");
    assertEquals(panel.bounds(), context.chamferedFillBounds().get(0), "共享交易面板根视图必须与宿主区域共用外轮廓");
    assertTrue(
        context.chamferedFillBounds().get(0).width() - context.chamferedFillBounds().get(3).width()
            > 10f,
        "共享交易面板不能退回卡片级细框，否则带舷窗实机会只显示薄边");
    assertTrue(panel.hasTextField("quantity"));
    assertFalse(field.isFocused());
    assertTrue(field.bounds().width() >= 120f);
    float centerX = field.bounds().x() + field.bounds().width() * 0.5f;
    float centerY = field.bounds().y() + field.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(centerX, centerY, 0)));
    assertTrue(field.isFocused());
    UiFrameworkTestSupport.RecordingRenderContext focusedContext = context();
    root.layout(UiRect.viewport(320f, 84f), focusedContext);
    root.paint(focusedContext);
    assertTrue(focusedContext.strokes().isEmpty());
    // 焦点只改变下沉输入框的外圈混色，不再追加一条细描边；整棵面板重绘后几何仍应是切角装甲填充。
    assertTrue(focusedContext.chamferedStrokes().isEmpty());
    assertTrue(focusedContext.chamferedFillBounds().size() >= 2);
    assertFalse(
        context.chamferedFills().equals(focusedContext.chamferedFills()),
        "focusing the input must still change its visible armored rim color");

    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_A, UiInputEventV1.MODIFIER_CONTROL)));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(0, 0, '4')));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(0, 0, '2')));
    assertEquals("42", field.text());
    assertEquals("42", changed.get());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(0, 0, 'x')));
    assertEquals("42", field.text());

    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_A, UiInputEventV1.MODIFIER_CONTROL)));
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.keyDown(UiInputEventV1.KEY_V, UiInputEventV1.MODIFIER_CONTROL)));
    assertEquals("250", field.text());
    assertEquals("250", changed.get());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertEquals("250", submitted.get());
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ESCAPE, 0)));
    assertEquals(1, cancelled.get());
  }

  @Test
  @SuppressFBWarnings(
      value = "SIC_INNER_SHOULD_BE_STATIC_ANON",
      justification = "The test listener is a stateless no-op input stub.")
  void inlineTextFieldStopsSelectionDragWhenReleaseEventWasLost() {
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Collections.<TradingFormContentV1.BlockV1>singletonList(
                TradingFormContentV1.row(
                    32,
                    0,
                    TradingFormContentV1.textFieldCell(
                        new TradingFormContentV1.TextInputSpecV1(
                            "amount",
                            "123456",
                            "0",
                            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                            true,
                            new TradingFormContentV1.TextInputListenerV1() {
                              @Override
                              public void changed(String value) {}

                              @Override
                              public void submitted(String value) {}

                              @Override
                              public void cancelled() {}
                            },
                            new PreviewClipboard("")),
                        1f,
                        120))));
    TradingPanelViewV1 panel = new TradingPanelViewV1(280, 80, content, 8, 4);
    UiRoot root = new UiRoot(panel);
    for (UiNode target : panel.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(280f, 80f), context);
    root.paint(context);

    TradingTextFieldV1 field = panel.textField("amount");
    float left = field.bounds().x() + 7.5f;
    float right = field.bounds().right() - 7.5f;
    float mid = (left + right) * 0.5f;
    float y = field.bounds().y() + field.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(left, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(right, y, 0, true)));
    // 模拟释放事件丢失：下一次移动明确报告主键已抬起，拖选必须结束并保留已有选区。
    assertTrue(root.dispatchInput(UiInputEventV1.pointerMove(mid, y, 0, false)));
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_BACKSPACE, 0)));
    assertEquals("", field.text());
  }

  @Test
  void longCjkAndEnglishFormTextWrapsInsideMeasuredClip() {
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.text(
                    "long-text",
                    TradingFormContentV1.TextRoleV1.BODY,
                    TradingFormContentV1.ToneV1.TEXT,
                    "星区交易所超长公司名称与 Long English company descriptor for clipping checks",
                    UiTextAlignment.LEFT),
                TradingFormContentV1.row(
                    44,
                    4,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "long-button",
                            "非常长的本地化操作按钮 Long localized action",
                            true,
                            false,
                            TradingFormContentV1.ToneV1.INFO,
                            UiComponentKitTest::noOp),
                        1f,
                        80))));
    TradingPanelViewV1 view = new TradingPanelViewV1(180, 140, content, 6, 4);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(180f, 140f), context);
    root.paint(context);

    Text text = view.form().text("long-text");
    assertTrue(text.textLayout().lines().size() >= 3);
    assertTrue(text.textLayout().width() <= text.bounds().width());
    assertFalse(context.pushedClips().isEmpty());
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void ticketFormAndCardStayBoundedAcrossMultiResolutionWorkstations() {
    int[][] viewports = {
      {1280, 720}, {1366, 768}, {1440, 900}, {1680, 1050}, {1920, 1080}, {2560, 1440}
    };
    for (int[] viewport : viewports) {
      TradingWorkstationLayoutV1 layout =
          TradingWorkstationLayoutV1.resolve(viewport[0], viewport[1], true, true, false, true);
      TradingWorkstationLayoutV1.Bounds bounds = layout.ticket();
      int width = Math.round(bounds.width());
      int height = Math.round(bounds.height());
      // 仓位卡预算由内容表格决定，与视口无关；剩余高度自动留给舷窗。
      int cardHeight = 208;
      TradingTicketViewV1 view =
          new TradingTicketViewV1(
              width,
              height,
              new TradingTicketViewV1.Content(
                  multiResolutionFormContent(), multiResolutionCardContent(), cardHeight));
      UiRoot root = new UiRoot(view);
      UiFrameworkTestSupport.RecordingRenderContext context = context();
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);

      assertTrue(view.scrollView().viewportBounds().isPositive());
      assertTrue(view.positionCard().bounds().isPositive());
      assertTrue(
          view.scrollView().bounds().bottom() <= view.positionCard().bounds().y() - 5.9f,
          "scroll must not overlap the position card at " + viewport[0] + "x" + viewport[1]);
      assertContained(view.positionCard(), view.positionCard().bounds());
      assertEquals(context.pushedClips().size(), context.popCount());
      assertFalse(context.fills().isEmpty());
      assertFalse(context.texts().isEmpty());
      assertFalse(view.action("submit").bounds().height() <= 0f);
      assertFalse(view.slider("leverage").bounds().width() <= 0f);
    }
  }

  @Test
  void tableMeasuresCellsAndSelectsRowsWithoutFixedButtonColumns() {
    AtomicInteger selected = new AtomicInteger(-1);
    Table table =
        new Table(
            UiStyle.fixed(240, 200),
            Arrays.asList(
                new Table.Column("公司", 2f, 100, UiTextAlignment.LEFT),
                new Table.Column("涨跌", 1f, 70, UiTextAlignment.RIGHT)),
            Arrays.asList(
                new Table.Row("a", Arrays.asList("天工集团", "+1.25%")),
                new Table.Row("b", Arrays.asList("深锚资源系统", "-0.30%"))),
            UiTextStyle.singleLine("test", 16).ellipsize(true),
            0xffffffff,
            0xffddeeff,
            24,
            4,
            26,
            (row, index) -> selected.set(index));
    UiRoot root = new UiRoot(table);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(240f, 200f), context);
    root.paint(context);

    assertEquals(2, table.rowHeights().size());
    assertTrue(table.rowHeights().get(0).intValue() >= 24);
    assertTrue(context.strokes().isEmpty());
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertEquals(-1, selected.get(), "row selection must wait for release inside the pressed row");
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 62f, 0)));
    assertEquals(1, selected.get());
    assertTrue(context.texts().size() >= 6);
  }

  @Test
  void tableRowSelectionCancelsOnOutsideReleaseOrLostPointerCapture() {
    List<Integer> selected = new ArrayList<Integer>();
    Table table =
        new Table(
            UiStyle.fixed(240, 200),
            Arrays.asList(
                new Table.Column("公司", 2f, 100, UiTextAlignment.LEFT),
                new Table.Column("涨跌", 1f, 70, UiTextAlignment.RIGHT)),
            Arrays.asList(
                new Table.Row("a", Arrays.asList("天工集团", "+1.25%")),
                new Table.Row("b", Arrays.asList("深锚资源系统", "-0.30%"))),
            UiTextStyle.singleLine("test", 16).ellipsize(true),
            0xffffffff,
            0xffddeeff,
            24,
            4,
            26,
            (row, index) -> selected.add(Integer.valueOf(index)));
    UiRoot root = new UiRoot(table);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(240f, 200f), context);

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 190f, 0)));
    assertTrue(selected.isEmpty(), "release outside the pressed row must not select");

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertTrue(root.releasePointerCapture());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerUp(20f, 62f, 0)));
    assertTrue(selected.isEmpty(), "lost pointer capture must discard the pending row");

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 62f, 0)));
    assertEquals(Collections.singletonList(Integer.valueOf(1)), selected);
  }

  @Test
  void tableVerticallyCentersPaddedCellTextBlock() {
    Table table =
        new Table(
            UiStyle.of().fillWidth(true),
            java.util.Collections.singletonList(
                new Table.Column("代码", 1f, 60, UiTextAlignment.LEFT)),
            java.util.Collections.singletonList(
                new Table.Row("row-a", java.util.Collections.singletonList("ALPHA"))),
            UiTextStyle.singleLine("test", 14),
            0xffffffff,
            0xffffffff,
            34,
            6,
            30,
            null);
    UiRoot root = new UiRoot(table);
    UiFrameworkTestSupport.RecordingRenderContext context = context();

    root.layout(UiRect.viewport(120f, 80f), context);
    root.paint(context);

    assertTrue(
        context.texts().get(1).startsWith("ALPHA:UiRect(6.0,39.5,108.0,15.0):test:"),
        context.texts().get(1));
  }

  @Test
  void tableUsesAngularArmorHeaderWithoutVerticalGridDividers() {
    Table table =
        new Table(
            UiStyle.fixed(240, 120),
            Arrays.asList(
                new Table.Column("公司", 1f, 60, UiTextAlignment.LEFT),
                new Table.Column("涨跌", 1f, 60, UiTextAlignment.RIGHT),
                new Table.Column("成交", 1f, 60, UiTextAlignment.RIGHT)),
            Collections.singletonList(
                new Table.Row("row-a", Arrays.asList("天工集团", "+1.25%", "1280"))),
            UiTextStyle.singleLine("test", 14),
            0xffffffff,
            0xffddeeff,
            34,
            6,
            30,
            null);
    UiRoot root = new UiRoot(table);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(240f, 120f), context);
    root.paint(context);

    for (UiRect rect : context.fillBounds()) {
      if (Math.abs(rect.width() - 1f) < 0.001f
          && rect.x() > 0f
          && rect.x() < 240f
          && rect.height() >= 20f) {
        throw new AssertionError("table must not paint vertical grid dividers: " + rect);
      }
    }
    assertTrue(
        !context.chamferedFillBounds().isEmpty(),
        "table header must use shared chamfered armor geometry rather than a rounded capsule");
  }

  @Test
  void commandBarCombinesNavigationClockAccountAndCloseInOneRetainedTree() {
    AtomicInteger closes = new AtomicInteger();
    AtomicInteger portholes = new AtomicInteger();
    AtomicInteger trades = new AtomicInteger();
    List<TradingNavigationViewV1.Item> primaryItems =
        Arrays.asList(
            new TradingNavigationViewV1.Item("trade", "交易", true, true, trades::incrementAndGet),
            new TradingNavigationViewV1.Item(
                "markets", "行情", true, false, UiComponentKitTest::noOp),
            new TradingNavigationViewV1.Item("orders", "订单", true, false, UiComponentKitTest::noOp),
            new TradingNavigationViewV1.Item(
                "account", "账户", true, false, UiComponentKitTest::noOp),
            new TradingNavigationViewV1.Item(
                "company", "公司", true, false, UiComponentKitTest::noOp));
    TradingWorkstationHeaderViewV1.Navigation navigation =
        new TradingWorkstationHeaderViewV1.Navigation(
            primaryItems,
            new TradingNavigationViewV1.Item(
                "porthole", "舷窗", true, true, portholes::incrementAndGet),
            new TradingNavigationViewV1.Item(
                "trade-director", "交易总监", false, false, UiComponentKitTest::noOp),
            new TradingNavigationViewV1.Item("index", "指数", false, false, UiComponentKitTest::noOp),
            Arrays.asList(
                new SectorBreadthTableViewV1.EntryV1(
                    "农业", "+0.06%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "水产", "-0.12%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "采矿", "+0.70%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "精炼", "+0.20%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "能源加工", "+0.31%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "重工业", "-0.44%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "消费品", "+0.18%", SectorBreadthTableViewV1.ToneV1.POSITIVE)));
    TradingWorkstationHeaderViewV1.Content content =
        new TradingWorkstationHeaderViewV1.Content(
            "3月 26日, 206",
            "12:21",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1("净资产", "1000"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("现金余额", "800"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("总负债", "200"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("可用保证金", "300")),
            "关闭 [ESC]",
            closes::incrementAndGet,
            navigation);
    int headerHeight = (int) TradingWorkstationLayoutV1.HEADER_HEIGHT;
    TradingWorkstationHeaderViewV1 view =
        new TradingWorkstationHeaderViewV1(1920, headerHeight, content);
    UiRoot root = new UiRoot(view);
    for (Button button : view.navigationView().buttons()) {
      root.registerFocusTarget(button);
    }
    root.registerFocusTarget(view.portholeButton());
    root.registerFocusTarget(view.closeButton());
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(1920f, headerHeight), context);

    TradingWorkstationHeaderLayoutV1 slots =
        TradingWorkstationHeaderLayoutV1.resolve(1920f, headerHeight);
    List<UiNode> children = view.children();
    assertEquals(8, children.size());
    assertSame(view.navigationView(), children.get(0));
    assertSame(view.sectorBreadthView(), children.get(1));
    assertSame(view.tradeDirectorButton(), children.get(2));
    assertSame(view.indexButton(), children.get(3));
    assertSame(view.portholeButton(), children.get(6));
    assertSame(view.closeButton(), children.get(7));
    assertSameBounds(slots.navigation(), children.get(0).bounds());
    assertSameBounds(cardSafeBounds(slots.ticker()), children.get(1).bounds());
    assertSameBounds(slots.tradeDirector(), children.get(2).bounds());
    assertSameBounds(slots.index(), children.get(3).bounds());
    assertSameBounds(cardSafeBounds(slots.time()), children.get(4).bounds());
    assertSameBounds(cardSafeBounds(slots.account()), children.get(5).bounds());
    assertSameBounds(slots.porthole(), children.get(6).bounds());
    assertSameBounds(slots.close(), children.get(7).bounds());
    List<Button> navigationButtons = view.navigationView().buttons();
    for (int index = 1; index < navigationButtons.size(); index++) {
      assertTrue(
          navigationButtons.get(index - 1).bounds().right()
              <= navigationButtons.get(index).bounds().x());
    }
    for (Button button : view.navigationView().buttons()) {
      assertInsideHeaderSafeArea(slots.navigation(), button);
      assertEquals(55f, button.bounds().width(), 0.5f);
      assertEquals(
          slots.navigation().height()
              - TradingWorkstationHeaderLayoutV1.NAVIGATION_BUTTON_VERTICAL_INSET * 2f,
          button.bounds().height(),
          0.5f);
    }
    assertFalse(view.tradeDirectorButton().isEnabled());
    assertFalse(view.indexButton().isEnabled());
    assertEquals(Button.ContourV1.SPACECRAFT, view.portholeButton().contour());
    assertEquals(Button.ContourV1.SPACECRAFT, view.closeButton().contour());
    float navigationY = children.get(0).bounds().y();
    root.paint(context);
    assertFalse(context.texts().isEmpty());

    view.setHoveredSlot(TradingWorkstationHeaderLayoutV1.SlotV1.NAVIGATION);
    UiFrameworkTestSupport.RecordingRenderContext hoverContext = context();
    root.layout(UiRect.viewport(1920f, headerHeight), hoverContext);
    assertEquals(navigationY, children.get(0).bounds().y());

    Button trade = view.navigationView().button("trade");
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerDown(
                trade.bounds().x() + trade.bounds().width() * 0.5f,
                trade.bounds().y() + trade.bounds().height() * 0.5f,
                0)));
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerUp(
                trade.bounds().x() + trade.bounds().width() * 0.5f,
                trade.bounds().y() + trade.bounds().height() * 0.5f,
                0)));
    assertEquals(1, trades.get());

    float portholeX =
        view.portholeButton().bounds().x() + view.portholeButton().bounds().width() * 0.5f;
    float portholeY =
        view.portholeButton().bounds().y() + view.portholeButton().bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(portholeX, portholeY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(portholeX, portholeY, 0)));
    assertEquals(1, portholes.get());

    float closeX = view.closeButton().bounds().x() + view.closeButton().bounds().width() * 0.5f;
    float closeY = view.closeButton().bounds().y() + view.closeButton().bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(closeX, closeY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(closeX, closeY, 0)));
    assertEquals(1, closes.get());
  }

  @Test
  void workstationHeaderFixtureKeepsRuntimeWorkspaceIdsAndDisabledPlaceholders() {
    List<String> actions = new ArrayList<String>();
    TradingWorkstationHeaderViewV1.Content content =
        WorkstationHeaderFixtureContentV1.create(WorkspaceId.ACCOUNT, text -> text, actions::add);
    TradingWorkstationHeaderViewV1.Navigation navigation = content.navigation();

    List<String> primaryIds = new ArrayList<String>();
    for (TradingNavigationViewV1.Item item : navigation.primaryItems()) {
      primaryIds.add(item.id());
    }
    assertEquals(
        Arrays.asList("instrument", "markets", "orders", "account", "company_research"),
        primaryIds);
    assertTrue(navigation.primaryItems().get(3).selected());
    assertFalse(navigation.primaryItems().get(4).selected());
    assertFalse(navigation.tradeDirectorItem().enabled());
    assertFalse(navigation.indexItem().enabled());

    // 公司导航必须发送输入路由接受的枚举 ID，不能把真实下划线改写成展示用连字符。
    navigation.primaryItems().get(4).activate();
    navigation.portholeItem().activate();
    int beforeDisabled = actions.size();
    navigation.tradeDirectorItem().activate();
    navigation.indexItem().activate();
    assertEquals(beforeDisabled, actions.size());
    assertEquals(
        Arrays.asList("sxb.workspace:company_research", "sxb.workspace:porthole"), actions);

    int headerHeight = (int) TradingWorkstationLayoutV1.HEADER_HEIGHT;
    TradingWorkstationHeaderViewV1 view =
        new TradingWorkstationHeaderViewV1(1920, headerHeight, content);
    UiRoot root = new UiRoot(view);
    root.registerFocusTarget(view.closeButton());
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(1920f, headerHeight), context);
    float closeX = view.closeButton().bounds().x() + view.closeButton().bounds().width() * 0.5f;
    float closeY = view.closeButton().bounds().y() + view.closeButton().bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(closeX, closeY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(closeX, closeY, 0)));
    assertEquals("sxb.close", actions.get(actions.size() - 1));
  }

  @Test
  void staleInspectorFixtureCoversCommittedSnapshotWithoutFakeActions() {
    ReadOnlyDataContentV1 content = StaleInspectorFixtureContentV1.create(text -> "EN:" + text);

    assertEquals(12, content.blocks().size());
    assertTrue(content.toolbarActions().isEmpty());
    assertNull(content.pager());
    ReadOnlyDataContentV1.TextV1 warning = (ReadOnlyDataContentV1.TextV1) content.blocks().get(0);
    assertEquals(ReadOnlyDataContentV1.TextRoleV1.SECTION, warning.role());
    assertEquals(ReadOnlyDataContentV1.ToneV1.WARNING, warning.tone());
    assertEquals("EN:数据暂不可用 / 已暂停交易", warning.text());
    ReadOnlyDataContentV1.TextV1 company = (ReadOnlyDataContentV1.TextV1) content.blocks().get(2);
    assertEquals("EN:科尔文材料集团", company.text());
    assertEquals(PlayerFactionColorPresetV1.PURPLE.displayArgb(), company.colorArgb());
    ReadOnlyDataContentV1.TextV1 activeSection =
        (ReadOnlyDataContentV1.TextV1) content.blocks().get(7);
    assertEquals(ReadOnlyDataContentV1.ToneV1.MUTED, activeSection.tone());
    assertEquals("EN:活动订单", activeSection.text());
    ReadOnlyDataContentV1.TextV1 fillsSection =
        (ReadOnlyDataContentV1.TextV1) content.blocks().get(10);
    assertEquals("EN:最近成交", fillsSection.text());
  }

  @Test
  void accountFundsUseBorderlessFourColumnTableAlignment() {
    List<TradingNavigationViewV1.Item> primaryItems =
        Collections.singletonList(
            new TradingNavigationViewV1.Item("trade", "交易", true, true, UiComponentKitTest::noOp));
    TradingWorkstationHeaderViewV1.Navigation navigation =
        new TradingWorkstationHeaderViewV1.Navigation(
            primaryItems, null, null, null, "市场 1 涨 / 1 跌");
    TradingWorkstationHeaderViewV1.Content content =
        new TradingWorkstationHeaderViewV1.Content(
            "3月 26日, 206",
            "12:21",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1("净资产", "128.24M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("现金余额", "98.92M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("总负债", "312.40M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("可用保证金", "0.00 cr")),
            "关闭 [ESC]",
            UiComponentKitTest::noOp,
            navigation);
    int headerHeight = (int) TradingWorkstationLayoutV1.HEADER_HEIGHT;
    TradingWorkstationHeaderViewV1 view =
        new TradingWorkstationHeaderViewV1(1920, headerHeight, content);
    UiRoot root = new UiRoot(view);
    root.layout(UiRect.viewport(1920f, headerHeight), context());

    Grid fundsGrid =
        (Grid)
            view.children().stream()
                .filter(Grid.class::isInstance)
                .findFirst()
                .orElseThrow(() -> new AssertionError("header funds grid missing"));
    List<UiNode> cells = fundsGrid.children();
    assertEquals(10, cells.size());
    Text firstLabel = (Text) cells.get(0);
    Text firstValue = (Text) cells.get(1);
    Text secondLabel = (Text) cells.get(3);
    Text secondValue = (Text) cells.get(4);
    Text thirdLabel = (Text) cells.get(5);
    Text thirdValue = (Text) cells.get(6);
    Text fourthLabel = (Text) cells.get(8);
    Text fourthValue = (Text) cells.get(9);

    assertEquals(firstLabel.bounds().x(), thirdLabel.bounds().x(), 0.5f);
    assertEquals(firstValue.bounds().right(), thirdValue.bounds().right(), 0.5f);
    assertEquals(secondLabel.bounds().x(), fourthLabel.bounds().x(), 0.5f);
    assertEquals(secondValue.bounds().right(), fourthValue.bounds().right(), 0.5f);
    // 资金格不是四列独立数据：每行由两组“标签+数值”组成，组间必须保留清晰列距，
    // 否则英文数值会紧贴下一项标签，在截图里看起来像一个连续字符串。
    assertTrue(secondLabel.bounds().x() - firstValue.bounds().right() >= 10f);
    assertTrue(fourthLabel.bounds().x() - thirdValue.bounds().right() >= 10f);
    assertEquals(UiTextAlignment.LEFT, firstLabel.textStyle().alignment());
    assertEquals(UiTextAlignment.RIGHT, firstValue.textStyle().alignment());
    assertEquals(UiTextAlignment.LEFT, secondLabel.textStyle().alignment());
    assertEquals(UiTextAlignment.RIGHT, secondValue.textStyle().alignment());
    for (UiNode cell : cells) {
      Text text = (Text) cell;
      if (!text.text().isEmpty()) {
        assertFalse(text.textLayout().truncated());
      }
    }

    TradingWorkstationHeaderViewV1 englishView =
        new TradingWorkstationHeaderViewV1(
            1920,
            headerHeight,
            new TradingWorkstationHeaderViewV1.Content(
                "Mar 26, 206",
                "12:21",
                Arrays.asList(
                    new TradingWorkstationHeaderViewV1.FundsMetricV1("Net assets", "128.24M cr"),
                    new TradingWorkstationHeaderViewV1.FundsMetricV1("Cash", "98.92M cr"),
                    new TradingWorkstationHeaderViewV1.FundsMetricV1("Debt", "312.40M cr"),
                    new TradingWorkstationHeaderViewV1.FundsMetricV1("Avail. margin", "0.00 cr")),
                "Close [ESC]",
                UiComponentKitTest::noOp,
                navigation));
    UiRoot englishRoot = new UiRoot(englishView);
    englishRoot.layout(UiRect.viewport(1920f, headerHeight), context());
    Grid englishFundsGrid =
        (Grid)
            englishView.children().stream()
                .filter(Grid.class::isInstance)
                .findFirst()
                .orElseThrow(() -> new AssertionError("English header funds grid missing"));
    List<UiNode> englishCells = englishFundsGrid.children();
    for (UiNode cell : englishCells) {
      Text text = (Text) cell;
      if (text.text().isEmpty()) {
        continue;
      }
      assertFalse(
          text.textLayout().truncated(),
          "English funds cell truncated: "
              + text.text()
              + " bounds="
              + text.bounds()
              + " measured="
              + text.textLayout().width());
    }
  }

  @Test
  void workstationHeaderArmorCardsKeepTickerClockAndFundsTextInsideSafeBounds() {
    List<SectorBreadthTableViewV1.EntryV1> breadth =
        Arrays.asList(
            new SectorBreadthTableViewV1.EntryV1(
                "农业", "+0.06%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "水产", "-0.12%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "采矿", "+0.70%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "精炼", "+0.20%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "能源加工", "+0.31%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "重工业", "-0.44%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "消费品", "+0.18%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "防务", "+0.42%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "航运", "-0.08%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
            new SectorBreadthTableViewV1.EntryV1(
                "金融", "+0.11%", SectorBreadthTableViewV1.ToneV1.POSITIVE));
    TradingWorkstationHeaderViewV1.Navigation navigation =
        new TradingWorkstationHeaderViewV1.Navigation(
            Collections.singletonList(
                new TradingNavigationViewV1.Item(
                    "trade", "交易", true, true, UiComponentKitTest::noOp)),
            null,
            null,
            null,
            breadth);
    TradingWorkstationHeaderViewV1.Content content =
        new TradingWorkstationHeaderViewV1.Content(
            "206-03-26",
            "12:21",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1("净资产", "289.00K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("现金余额", "289.00K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("总负债", "0.0000 cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("可用保证金", "289.00K cr")),
            "关闭 [ESC]",
            UiComponentKitTest::noOp,
            navigation);
    int headerHeight = (int) TradingWorkstationLayoutV1.HEADER_HEIGHT;
    TradingWorkstationHeaderViewV1 view =
        new TradingWorkstationHeaderViewV1(1920, headerHeight, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(1920f, headerHeight), context);
    root.paint(context);

    TradingWorkstationHeaderLayoutV1 slots =
        TradingWorkstationHeaderLayoutV1.resolve(1920f, headerHeight);
    List<Text> headerTexts = new ArrayList<Text>();
    collectTextNodes(view, headerTexts);
    assertTrue(
        headerTexts.size() >= 26, "header cards should expose all ticker, clock and funds text");
    assertTextInsideArmorSafeRect(slots.ticker(), headerTexts, "ticker");
    assertTextInsideArmorSafeRect(slots.time(), headerTexts, "clock");
    assertTextInsideArmorSafeRect(slots.account(), headerTexts, "funds");
    for (Text text : headerTexts) {
      if (text.text().isEmpty() || !text.bounds().isPositive()) {
        continue;
      }
      assertTrue(
          text.textLayout().height() <= text.bounds().height() + 0.5f,
          text.text()
              + " line box exceeds its header slot: "
              + text.textLayout().height()
              + " > "
              + text.bounds().height());
    }
  }

  private static UiFrameworkTestSupport.RecordingRenderContext context() {
    return new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
  }

  private static void collectTextNodes(UiNode node, List<Text> output) {
    if (node instanceof Text) {
      output.add((Text) node);
      return;
    }
    if (node instanceof UiContainer) {
      for (UiNode child : ((UiContainer) node).children()) {
        collectTextNodes(child, output);
      }
    }
  }

  private static void assertTextInsideArmorSafeRect(
      TradingWorkstationLayoutV1.Bounds slot, List<Text> texts, String label) {
    UiRect outer = UiRect.hostBounds(slot.x(), slot.y(), slot.width(), slot.height());
    UiRect safe = UiRoundedGlassPaintV1.panelTextSafeBounds(outer);
    int matched = 0;
    for (Text text : texts) {
      UiRect bounds = text.bounds();
      float centerX = (bounds.x() + bounds.right()) * 0.5f;
      float centerY = (bounds.y() + bounds.bottom()) * 0.5f;
      if (centerX < outer.x()
          || centerX > outer.right()
          || centerY < outer.y()
          || centerY > outer.bottom()) {
        continue;
      }
      matched++;
      assertTrue(
          bounds.x() >= safe.x() - 0.75f && bounds.right() <= safe.right() + 0.75f,
          label + " text leaves horizontal armor safe area: " + bounds + " vs " + safe);
      assertTrue(
          bounds.y() >= safe.y() - 0.75f && bounds.bottom() <= safe.bottom() + 0.75f,
          label + " text leaves vertical armor safe area: " + bounds + " vs " + safe);
    }
    assertTrue(matched > 0, label + " should contain measurable text");
  }

  private static TradingFormContentV1 multiResolutionFormContent() {
    return new TradingFormContentV1(
        Arrays.<TradingFormContentV1.BlockV1>asList(
            TradingFormContentV1.text(
                "ticket-instrument",
                TradingFormContentV1.TextRoleV1.TITLE,
                TradingFormContentV1.ToneV1.ACCENT,
                "奇科莫兹托克军械集团 / Sector Bourse Ordnance Group",
                UiTextAlignment.LEFT),
            TradingFormContentV1.row(
                30,
                5,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "buy",
                        "做多 LONG",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.POSITIVE,
                        UiComponentKitTest::noOp),
                    1f),
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "sell",
                        "做空 SHORT",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.NEGATIVE,
                        UiComponentKitTest::noOp),
                    1f)),
            TradingFormContentV1.row(
                28,
                5,
                TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "杠杆 Leverage",
                    0.9f,
                    44,
                    UiTextAlignment.LEFT),
                TradingFormContentV1.sliderCell(
                    new TradingFormContentV1.SliderSpecV1(
                        "leverage",
                        2,
                        8,
                        1,
                        4,
                        new int[] {2, 4, 6, 8},
                        TradingFormContentV1.ToneV1.ACCENT,
                        true,
                        (value, committed) -> noOp()),
                    2.4f,
                    80)),
            TradingFormContentV1.spacer(220),
            TradingFormContentV1.row(
                32,
                0,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "submit",
                        "买入 看涨 / Submit order",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.POSITIVE,
                        UiComponentKitTest::noOp),
                    1f))));
  }

  private static TradingFormContentV1 multiResolutionCardContent() {
    return new TradingFormContentV1(
        Arrays.<TradingFormContentV1.BlockV1>asList(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.SECTION,
                TradingFormContentV1.ToneV1.INFO,
                "当前仓位 / POSITION"),
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.POSITIVE,
                "多 100 股  盈亏 +318.00"),
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.TEXT,
                "回报率 +6.98%  保证金 4,559.00  强平 65.10"),
            TradingFormContentV1.text(
                "close-label",
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                "平仓比例 85%",
                UiTextAlignment.LEFT),
            TradingFormContentV1.row(
                26,
                0,
                TradingFormContentV1.sliderCell(
                    new TradingFormContentV1.SliderSpecV1(
                        "close-slider",
                        1,
                        100,
                        1,
                        85,
                        TradingSliderV1.evenMarkers(1, 100, 4),
                        TradingFormContentV1.ToneV1.INFO,
                        true,
                        (value, committed) -> noOp()),
                    1f,
                    80)),
            TradingFormContentV1.row(
                28,
                4,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "exit-plan",
                        "止盈/止损",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.WARNING,
                        UiComponentKitTest::noOp),
                    1f,
                    72),
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "close",
                        "平仓",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.ACCENT,
                        UiComponentKitTest::noOp),
                    1f,
                    72))));
  }

  private static void assertContained(UiContainer parent, UiRect containerBounds) {
    for (UiNode child : parent.children()) {
      UiRect childBounds = child.bounds();
      assertTrue(childBounds.width() >= 0f);
      assertTrue(childBounds.height() >= 0f);
      assertTrue(childBounds.x() >= containerBounds.x() - 0.01f);
      assertTrue(childBounds.y() >= containerBounds.y() - 0.01f);
      assertTrue(childBounds.right() <= containerBounds.right() + 0.01f);
      assertTrue(childBounds.bottom() <= containerBounds.bottom() + 0.01f);
      if (child instanceof UiContainer) {
        assertContained((UiContainer) child, containerBounds);
      }
    }
  }

  private static void assertInsideHeaderSafeArea(
      TradingWorkstationLayoutV1.Bounds slot, UiNode actual) {
    assertTrue(actual.bounds().x() > slot.x());
    assertTrue(actual.bounds().y() >= slot.y());
    assertTrue(actual.bounds().x() + actual.bounds().width() < slot.right());
    assertTrue(actual.bounds().y() + actual.bounds().height() <= slot.bottom());
  }

  private static void assertSameBounds(TradingWorkstationLayoutV1.Bounds expected, UiRect actual) {
    assertEquals(expected.x(), actual.x(), 0.5f);
    assertEquals(expected.y(), actual.y(), 0.5f);
    assertEquals(expected.width(), actual.width(), 0.5f);
    assertEquals(expected.height(), actual.height(), 0.5f);
  }

  private static void assertSameBounds(UiRect expected, UiRect actual) {
    assertEquals(expected.x(), actual.x(), 0.5f);
    assertEquals(expected.y(), actual.y(), 0.5f);
    assertEquals(expected.width(), actual.width(), 0.5f);
    assertEquals(expected.height(), actual.height(), 0.5f);
  }

  private static UiRect cardSafeBounds(TradingWorkstationLayoutV1.Bounds slot) {
    return UiRoundedGlassPaintV1.panelTextSafeBounds(
        UiRect.hostBounds(slot.x(), slot.y(), slot.width(), slot.height()));
  }

  private static void noOp() {
    return;
  }

  private static final class PreviewClipboard implements TradingTextFieldV1.ClipboardPort {
    private String text;

    private PreviewClipboard(String text) {
      this.text = text == null ? "" : text;
    }

    @Override
    public String readText() {
      return text;
    }

    @Override
    public void writeText(String value) {
      text = value == null ? "" : value;
    }
  }
}
