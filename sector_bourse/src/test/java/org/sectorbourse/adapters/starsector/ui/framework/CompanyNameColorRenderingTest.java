/*
 * 测试职责：验证运行时公司名颜色只作用于公司名片段，不覆盖侧栏其他列、表格语义列或选中态。
 * 失败诊断：先用记录上下文定位具体文本绘制项的颜色参数，再检查样式模型是否串用整行颜色。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TerminalThemeModeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

class CompanyNameColorRenderingTest {
  private static final int NAME_COLOR = 0xff1f4e79;
  private static final int SECOND_NAME_COLOR = 0xff6b3a00;

  @Test
  void marketRailColorsOnlyCompanyNameAndKeepsSelectedFocusAndChangeTone() {
    MarketRailContentV1 content =
        MarketRailContentV1.builder()
            .title("自选行情")
            .columns("公司", "最新", "周涨跌")
            .rows(
                Collections.singletonList(
                    new MarketRailContentV1.RowV1(
                        "row-a",
                        "天工集团",
                        "118.00",
                        "天工联合 · TGG",
                        "+2.10%",
                        MarketRailContentV1.ToneV1.POSITIVE,
                        "股票",
                        MarketRailContentV1.ToneV1.ACCENT,
                        true,
                        false,
                        NAME_COLOR,
                        CompanyNameColorRenderingTest::noOp,
                        CompanyNameColorRenderingTest::noOp)))
            .build();
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new MarketRailViewV1(280, 260, content), 280, 260);

    assertDrawColor(context.texts(), "天工集团", NAME_COLOR);
    assertDrawColor(context.texts(), "118.00", colors.focus());
    assertFalse(draw(context.texts(), "118.00").contains(hex(NAME_COLOR)));
    assertDrawColor(context.texts(), "+2.10%", MarketRailContentV1.ToneV1.POSITIVE.argb());
    assertFalse(draw(context.texts(), "+2.10%").contains(hex(NAME_COLOR)));
  }

  @Test
  void companyRailColorsOnlyNameWhileStatusKeepsLifecycleTone() {
    CompanyRailContentV1 content =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .columns("公司", "状态")
            .search(
                new CompanyRailContentV1.SearchV1(
                    "search",
                    "",
                    "搜索",
                    "查找",
                    true,
                    CompanyNameColorRenderingTest::noOp,
                    ignored -> noOp(),
                    ignored -> noOp(),
                    CompanyNameColorRenderingTest::noOp))
            .rows(
                Collections.singletonList(
                    new CompanyRailContentV1.RowV1(
                        "instrument:a",
                        "星际冶金集团",
                        "停牌",
                        CompanyRailContentV1.ToneV1.WARNING,
                        true,
                        NAME_COLOR,
                        CompanyNameColorRenderingTest::noOp)))
            .build();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new CompanyRailViewV1(320, 520, content), 320, 520);

    assertDrawColor(context.texts(), "星际冶金集团", NAME_COLOR);
    assertDrawColor(context.texts(), "停牌", CompanyRailContentV1.ToneV1.WARNING.argb());
    assertFalse(draw(context.texts(), "停牌").contains(hex(NAME_COLOR)));
  }

  @Test
  void screenerListColorsCompanyCellOnlyAndKeepsOtherColumnRules() {
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> noOp())
            .list(
                "行情列表",
                Arrays.asList(
                    new MarketScreenerContentV1.ColumnV1("公司", 0.34f, 120, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("行业", 0.22f, 80, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("涨跌", 0.2f, 70, UiTextAlignment.RIGHT),
                    new MarketScreenerContentV1.ColumnV1("状态", 0.24f, 80, UiTextAlignment.LEFT)),
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "instrument:a",
                        Arrays.asList("晶格材料集团", "采矿", "+1.20%", "上市"),
                        MarketScreenerContentV1.ToneV1.POSITIVE,
                        0,
                        "晶格材料集团",
                        NAME_COLOR)),
                "",
                (row, index) -> noOp())
            .build();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new MarketScreenerViewV1(880, 500, content), 880, 500);

    assertDrawColor(context.texts(), "晶格材料集团", NAME_COLOR);
    assertDrawColor(context.texts(), "采矿", UiTheme.defaults().colors().text());
    assertDrawColor(context.texts(), "+1.20%", MarketScreenerContentV1.ToneV1.POSITIVE.argb());
    assertDrawColor(context.texts(), "上市", MarketScreenerContentV1.ToneV1.POSITIVE.argb());
    assertFalse(draw(context.texts(), "采矿").contains(hex(NAME_COLOR)));
    assertFalse(draw(context.texts(), "上市").contains(hex(NAME_COLOR)));
  }

  @Test
  void selectedMarketRowUsesOneRoundedFocusSurfaceAndNeutralWhiteText() {
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> noOp())
            .list(
                "行情列表",
                Arrays.asList(
                    new MarketScreenerContentV1.ColumnV1("公司", 0.34f, 120, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("行业", 0.22f, 80, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("涨跌", 0.2f, 70, UiTextAlignment.RIGHT),
                    new MarketScreenerContentV1.ColumnV1("状态", 0.24f, 80, UiTextAlignment.LEFT)),
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "instrument:a",
                        Arrays.asList("晶格材料集团", "采矿", "+1.20%", "上市"),
                        MarketScreenerContentV1.ToneV1.POSITIVE,
                        0,
                        "晶格材料集团",
                        NAME_COLOR)),
                "instrument:a",
                (row, index) -> noOp())
            .build();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new MarketScreenerViewV1(880, 500, content), 880, 500);

    int primaryFill = UiTheme.defaults().colors().primaryAction();
    String primary = primaryFill == 0 ? "" : hex(primaryFill);
    int selectedInk = UiTheme.defaults().colors().inkFor(primaryFill);
    assertTrue(
        context.chamferedFills().stream()
            .anyMatch(value -> value.contains(":cuts=") && value.contains(":" + primary + ":0.96")),
        "selected market row must keep one primary armored fill under the white name");
    assertDrawColor(context.texts(), "晶格材料集团", selectedInk);
    assertDrawColor(context.texts(), "采矿", selectedInk);
    assertDrawColor(context.texts(), "+1.20%", selectedInk);
    assertDrawColor(context.texts(), "上市", selectedInk);
    assertFalse(
        context.texts().stream().anyMatch(value -> value.contains(":" + hex(NAME_COLOR) + ":")));
  }

  @Test
  void heatmapKeepsOnlyNameAndReturnWithoutFactionColorsOrDetailCopy() {
    MarketScreenerContentV1.HeatmapTileV1 tile =
        new MarketScreenerContentV1.HeatmapTileV1(
            "sector:a",
            "采矿",
            "+0.70%",
            "上涨 8   下跌 3   平盘 0",
            "领涨 晶格材料集团 +4.80%",
            MarketScreenerContentV1.ToneV1.POSITIVE,
            0.4f,
            false,
            "晶格材料集团",
            NAME_COLOR);
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.fixed(320, 112), Collections.singletonList(tile), ignored -> noOp());
    UiFrameworkTestSupport.RecordingRenderContext context = paint(heatmap, 320, 112);

    // 热力块只保留名称和涨跌幅；公司势力色与家数/领涨说明留在下方排行表和检查器。
    assertFalse(
        context.texts().stream().anyMatch(value -> value.contains(":" + hex(NAME_COLOR) + ":")));
    UiTheme.Colors colors = UiTheme.defaults().colors();
    String expectedInk =
        hex(colors.directionalInk(colors.directionalFill(UiSemanticToneV1.POSITIVE, 0.4f, false)));
    assertTrue(draw(context.texts(), "采矿").contains(":" + expectedInk + ":"));
    assertTrue(draw(context.texts(), "+0.70%").contains(":" + expectedInk + ":"));
    assertFalse(context.texts().stream().anyMatch(value -> value.startsWith("领涨 ")));
    assertFalse(context.texts().stream().anyMatch(value -> value.startsWith("上涨 ")));
  }

  @Test
  void readOnlyTableHighlightsOneCompanyColumnWithoutPollutingSemanticColumns() {
    ReadOnlyDataContentV1.RowV1 row =
        new ReadOnlyDataContentV1.RowV1(
            "order:a",
            Arrays.asList("买入", "公司A", "上市"),
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            1,
            "公司A",
            NAME_COLOR);
    ReadOnlyDataContentV1 content =
        new ReadOnlyDataContentV1(
            Collections.<String>emptyList(),
            0,
            null,
            Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
            Collections.<ReadOnlyDataContentV1.BlockV1>singletonList(
                ReadOnlyDataContentV1.table(
                    "",
                    Arrays.asList(
                        new ReadOnlyDataContentV1.ColumnV1("方向", 0.2f, 70, UiTextAlignment.LEFT),
                        new ReadOnlyDataContentV1.ColumnV1("公司", 0.5f, 140, UiTextAlignment.LEFT),
                        new ReadOnlyDataContentV1.ColumnV1("状态", 0.3f, 90, UiTextAlignment.LEFT)),
                    Collections.singletonList(row),
                    "",
                    null)),
            null);
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new ReadOnlyDataViewV1(600, 360, content), 600, 360);
    int rowTone = ReadOnlyDataContentV1.ToneV1.POSITIVE.argb();

    assertDrawColor(context.texts(), "公司A", NAME_COLOR);
    assertDrawColor(context.texts(), "买入", rowTone);
    assertDrawColor(context.texts(), "上市", rowTone);
    assertFalse(draw(context.texts(), "买入").contains(hex(NAME_COLOR)));
    assertFalse(draw(context.texts(), "上市").contains(hex(NAME_COLOR)));
  }

  @Test
  void contextHeaderHighlightsCompanyNamesInsideCombinedRows() {
    ContextHeaderContentV1 content =
        ContextHeaderContentV1.builder()
            .leading("公司研究 · 示例公司", ContextHeaderContentV1.ToneV1.ACCENT)
            .leadingHighlights(new UiTextHighlightV1("示例公司", NAME_COLOR))
            .detailRight("领涨 甲集团 +1.00%   领跌 乙集团 -2.00%", ContextHeaderContentV1.ToneV1.INFO)
            .detailRightHighlights(
                new UiTextHighlightV1("甲集团", NAME_COLOR),
                new UiTextHighlightV1("乙集团", SECOND_NAME_COLOR))
            .build();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new ContextHeaderViewV1(900, 52, content), 900, 52);

    assertDrawColor(context.texts(), "示例公司", NAME_COLOR);
    assertDrawColor(context.texts(), "甲集团", NAME_COLOR);
    assertDrawColor(context.texts(), "乙集团", SECOND_NAME_COLOR);
    assertFalse(draw(context.texts(), "公司研究 · ").contains(hex(NAME_COLOR)));
    assertFalse(draw(context.texts(), "领涨 ").contains(hex(NAME_COLOR)));
  }

  @Test
  void paleRuntimeCompanyColorIsComputedToSevenToOneOnPanelSurface() {
    int rawPale = 0xff8fc7ff;
    MarketRailContentV1 content =
        MarketRailContentV1.builder()
            .title("自选行情")
            .columns("公司", "最新", "周涨跌")
            .rows(
                Collections.singletonList(
                    new MarketRailContentV1.RowV1(
                        "row-pale",
                        "浅色公司",
                        "118.00",
                        "测试 · TST",
                        "+1.00%",
                        MarketRailContentV1.ToneV1.POSITIVE,
                        "股票",
                        MarketRailContentV1.ToneV1.ACCENT,
                        false,
                        false,
                        rawPale,
                        CompanyNameColorRenderingTest::noOp,
                        CompanyNameColorRenderingTest::noOp)))
            .build();
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new MarketRailViewV1(280, 260, content), 280, 260);

    int expected = colors.ensureContrast(rawPale, colors.surface(), 7.0d);
    assertTrue(TradingWorkstationPaletteV1.contrastRatio(expected, colors.surface()) >= 7.0d);
    assertDrawColor(context.texts(), "浅色公司", expected);
  }

  @Test
  void buttonTextColorIsComputedFromActualLightDarkAndSelectedSurface() {
    for (TerminalThemeModeV1 mode :
        new TerminalThemeModeV1[] {TerminalThemeModeV1.LIGHT, TerminalThemeModeV1.DARK}) {
      try {
        UiTheme.activateThemeMode(mode);
        UiTheme.Colors colors = UiTheme.defaults().colors();
        int rawPale = 0xff8fc7ff;
        Button button =
            new Button(
                UiStyle.of().width(120).height(30),
                "公司名称",
                UiTextStyle.singleLine("default13bold", 18),
                rawPale,
                ignored -> {
                  noOp();
                  return true;
                });
        UiFrameworkTestSupport.RecordingRenderContext normal = paint(button, 120, 30);
        int tintedSurface = TradingWorkstationPaletteV1.mixRgb(colors.surface(), rawPale, 0.12f);
        assertDrawColor(normal.texts(), "公司名称", colors.readableText(rawPale, tintedSurface));

        button.setSelected(true);
        UiFrameworkTestSupport.RecordingRenderContext selected = paint(button, 120, 30);
        assertDrawColor(
            selected.texts(),
            "公司名称",
            colors.readableText(colors.inkFor(colors.primaryAction()), colors.primaryAction()));
      } finally {
        UiTheme.resetActiveDirectionConvention();
      }
    }
  }

  @Test
  void tradingFormExplicitNameColorDoesNotChangeToneText() {
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.asList(
                TradingFormContentV1.text(
                    TradingFormContentV1.TextRoleV1.TITLE,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "公司标题",
                    NAME_COLOR),
                TradingFormContentV1.row(
                    30,
                    4,
                    TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.BODY,
                        TradingFormContentV1.ToneV1.TEXT,
                        "公司单元",
                        1f,
                        100,
                        UiTextAlignment.LEFT,
                        NAME_COLOR)),
                TradingFormContentV1.text(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "说明")));
    UiFrameworkTestSupport.RecordingRenderContext context =
        paint(new TradingFormViewV1(content, 8, 4), 420, 260);

    assertDrawColor(context.texts(), "公司标题", NAME_COLOR);
    assertDrawColor(context.texts(), "公司单元", NAME_COLOR);
    assertDrawColor(context.texts(), "说明", TradingFormContentV1.ToneV1.MUTED.argb());
  }

  private static UiFrameworkTestSupport.RecordingRenderContext paint(
      UiNode node, int width, int height) {
    UiRoot root = new UiRoot(node);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(width, height), context);
    root.paint(context);
    return context;
  }

  private static String draw(List<String> texts, String text) {
    return texts.stream()
        .filter(value -> value.startsWith(text + ":"))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing draw: " + text + " in " + texts));
  }

  private static void assertDrawColor(List<String> texts, String text, int colorArgb) {
    String value = draw(texts, text);
    assertTrue(
        value.contains(":" + hex(colorArgb) + ":"),
        "expected color " + hex(colorArgb) + " for " + text + ", got " + value);
  }

  private static String hex(int argb) {
    return Integer.toHexString(argb);
  }

  private static void noOp() {
    return;
  }
}
