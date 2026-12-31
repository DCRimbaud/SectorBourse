/*
 * 职责：为行情页“列表 / 行业热力图 / 公司热力图”和右侧市场检查器构造共享 retained 内容。
 * 输入/输出：视口与预览数据输出 PNG 像素；不读取游戏、存档、运行时或正式公司数据。
 * 不变量：列表、热度图和检查器全部通过 MarketScreenerViewV1 / ReadOnlyDataViewV1 绘制，不另画假页面。
 * 边界：只用于 LAYOUT SCHEMATIC 预检；所有可见文字为玩家文案，不出现内部 ID、枚举名或诊断码。
 * 失败语义：非法尺寸由共享视图拒绝，不能吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRankingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 行情页共享 retained 视图的 Java2D 示意入口。 */
final class PreviewMarketScreenerV1 {
  private PreviewMarketScreenerV1() {}

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    MarketScreenerViewV1 view =
        new MarketScreenerViewV1(viewWidth, viewHeight, marketContent(viewWidth, viewHeight));
    UiRoot root = new UiRoot(view);
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(x), Math.round(y));
      viewGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, 0L);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      root.paint(context);
    } finally {
      viewGraphics.dispose();
    }
  }

  /** 使用生产排行 Modal 绘制离线场景，保证遮罩、卡片和全量表格不出现预览第二实现。 */
  static void drawRankingOverlay(
      Graphics2D graphics, float rootWidth, float rootHeight, MarketScreenerContentV1 content) {
    int panelWidth = MarketRankingOverlayPanelV1.widthFor(rootWidth);
    int panelHeight = MarketRankingOverlayPanelV1.heightFor(rootHeight, content.rows().size());
    MarketRankingOverlayPanelV1 overlay =
        new MarketRankingOverlayPanelV1(
            panelWidth,
            panelHeight,
            content,
            "关闭",
            PreviewMarketScreenerV1::noOp,
            PreviewMarketScreenerV1::noOp);
    UiRoot root = new UiRoot(new TradingModalScrimV1());
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      UiRect viewport = UiRect.viewport(rootWidth, rootHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, 0L);
      root.layout(viewport, context);
      root.openLayer(
          UiLayerKindV1.MODAL,
          overlay,
          UiRect.hostBounds(
              (rootWidth - panelWidth) * 0.5f,
              (rootHeight - panelHeight) * 0.5f,
              panelWidth,
              panelHeight),
          null);
      // 运行时宿主会在 openLayer 后由 RetainedOverlayHostPlugin.render 再执行一次带真实主题字体的
      // UiRoot.layout；这里不能停在 openLayer 的 FALLBACK 预布局，否则中文源串在布局阶段按假宽度
      // 单行排完，绘制阶段翻成英文后才发现越界。复跑同一 context 即与运行时首帧一致。
      root.layout(viewport, context);
      for (org.sectorbourse.adapters.starsector.ui.framework.UiNode target :
          overlay.focusTargets()) {
        root.registerFocusTarget(target);
      }
      root.requestFocus(overlay.closeButton());
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  static ReadOnlyDataContentV1 inspectorContent() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "市场信息"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.FOCUS,
            "晶格材料集团",
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    String protagonistName = PreviewCopyV1.t("晶格材料集团");
    String protagonistDetail = PreviewCopyV1.t("晶格材料集团 - 采矿 - 有机物、矿石");
    // 右侧检查器与运行时共用“指标条 → 报价表 → 公司与持仓表 → 操作”结构；
    // 样本值与运行时字段一一对应，预览门禁会拒绝超出列宽的中英文文本。
    blocks.add(
        ReadOnlyDataContentV1.highlightedText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            protagonistDetail,
            protagonistName,
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            PreviewCopyV1.t("行情快照"),
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("最新价"), "1692.00", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("今日"), "+2.10%", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("周涨跌"), "+4.80%", ReadOnlyDataContentV1.ToneV1.POSITIVE))));
    blocks.add(
        ReadOnlyDataContentV1.table(
            PreviewCopyV1.t("买卖报价"),
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1(
                    PreviewCopyV1.t("买价"), 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1(
                    PreviewCopyV1.t("卖价"), 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1(
                    PreviewCopyV1.t("价差"), 1f, 54, UiTextAlignment.RIGHT)),
            java.util.Collections.singletonList(
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-quote",
                    Arrays.asList("112.72", "112.88", "0.16"),
                    ReadOnlyDataContentV1.ToneV1.TEXT)),
            "",
            null));
    blocks.add(
        ReadOnlyDataContentV1.table(
            PreviewCopyV1.t("公司与持仓"),
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1(
                    PreviewCopyV1.t("项目"), 0.52f, 92, UiTextAlignment.LEFT),
                new ReadOnlyDataContentV1.ColumnV1(
                    PreviewCopyV1.t("数据"), 0.48f, 92, UiTextAlignment.RIGHT)),
            Arrays.asList(
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-cap",
                    Arrays.asList(PreviewCopyV1.t("当前市值"), "9.15M cr"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-coverage",
                    Arrays.asList(PreviewCopyV1.t("覆盖市场"), "6"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-observed",
                    Arrays.asList(PreviewCopyV1.t("最近更新"), "206-03-05"),
                    ReadOnlyDataContentV1.ToneV1.MUTED),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-position",
                    Arrays.asList(PreviewCopyV1.t("当前持仓"), "0"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-orders",
                    Arrays.asList(PreviewCopyV1.t("活动委托"), "0"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-status",
                    Arrays.asList(PreviewCopyV1.t("市场状态"), PreviewCopyV1.t("可交易")),
                    ReadOnlyDataContentV1.ToneV1.INFO)),
            "",
            null));
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-enter-trade", "进入交易", true, false, PreviewMarketScreenerV1::noOp));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-watchlist", "加入自选", true, false, PreviewMarketScreenerV1::noOp));
    blocks.add(ReadOnlyDataContentV1.actionList("", actions));
    return new ReadOnlyDataContentV1(
        java.util.Collections.<String>emptyList(),
        0,
        null,
        java.util.Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  static MarketScreenerContentV1 marketContent(int viewWidth, int viewHeight) {
    boolean heatmap =
        "heatmap".equalsIgnoreCase(System.getProperty("sxb.preview.marketView", "list"));
    boolean companyHeatmap =
        heatmap
            && "company"
                .equalsIgnoreCase(System.getProperty("sxb.preview.marketHeatmapScope", "industry"));
    MarketScreenerContentV1.ViewV1 selectedView =
        heatmap ? MarketScreenerContentV1.ViewV1.HEATMAP : MarketScreenerContentV1.ViewV1.LIST;
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    if (heatmap) {
      toolbar.add(action("preview-heat-scope-industry", "行业", !companyHeatmap));
      toolbar.add(action("preview-heat-scope-company", "公司", companyHeatmap));
      if (companyHeatmap) {
        toolbar.add(action("market-industry-filter", "行业筛选", false));
      }
      toolbar.add(action("market-open-ranking", companyHeatmap ? "公司排行" : "板块排行", false));
    }
    toolbar.add(action("preview-market-sort-change", "涨跌", true));
    toolbar.add(action("preview-market-sort-cap", "市值", false));
    toolbar.add(action("preview-market-group", "势力", false));
    toolbar.add(action("preview-market-period", "周涨跌 >", false));
    MarketScreenerContentV1.BuilderV1 builder =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(selectedView, index -> noOp())
            .toolbar(toolbar)
            .summary(
                "82 家上市公司   上涨 51   下跌 27   平盘 4   待历史 0",
                "观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%   采矿 +0.70%   "
                    + "商业服务 -0.70%   能源加工 -0.60%   重工业 -0.59%")
            .breadth(51, 27, 4)
            .emptyMessage("当前筛选没有可比较的公司。");
    if (companyHeatmap) {
      // 公司模式展示完整样本集合；正式运行同样一次传入全部筛选结果并交给外层 ScrollView。
      int rowCount = PreviewCatalogSampleV1.PUBLIC_NAMES.length;
      List<MarketScreenerContentV1.RowV1> rows = companyRows(rowCount);
      List<MarketScreenerContentV1.HeatmapTileV1> tiles =
          new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(rowCount);
      for (int index = 0; index < rowCount; index++) {
        MarketScreenerContentV1.RowV1 row = rows.get(index);
        String change = row.cells().get(3);
        tiles.add(
            new MarketScreenerContentV1.HeatmapTileV1(
                row.rowId(),
                row.cells().get(0),
                change,
                "",
                "",
                row.tone(),
                percentIntensity(change),
                index == 0,
                "",
                0,
                marketCapWeight(row.cells().get(4))));
      }
      builder
          .list(
              "公司排行",
              listColumns(),
              rows,
              rowCount == 0 ? "" : rows.get(0).rowId(),
              (row, index) -> noOp())
          .heatmap("公司热力图 · 周涨跌", tiles, ignored -> noOp())
          .footnote("");
    } else if (heatmap) {
      List<String[]> sectors = heatSectors();
      Map<String, Double> sectorWeights = previewSectorHeatWeights();
      List<MarketScreenerContentV1.HeatmapTileV1> tiles =
          new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(sectors.size());
      List<MarketScreenerContentV1.RowV1> rows =
          new ArrayList<MarketScreenerContentV1.RowV1>(sectors.size());
      for (int index = 0; index < sectors.size(); index++) {
        String[] sector = sectors.get(index);
        double returnValue = Double.parseDouble(sector[2]);
        MarketScreenerContentV1.ToneV1 tone =
            returnValue > 0
                ? MarketScreenerContentV1.ToneV1.POSITIVE
                : returnValue < 0
                    ? MarketScreenerContentV1.ToneV1.NEGATIVE
                    : MarketScreenerContentV1.ToneV1.MUTED;
        String leaderName = noLeader(sector[6]) ? "" : sector[6];
        String leaderShort = PreviewCopyV1.english() ? compactLeaderName(leaderName) : leaderName;
        String leaderDisplay = PreviewCopyV1.t(leaderShort);
        int leaderColor =
            PlayerFactionColorPresetV1.values()[index % PlayerFactionColorPresetV1.values().length]
                .displayArgb();
        tiles.add(
            new MarketScreenerContentV1.HeatmapTileV1(
                "preview-sector-" + index,
                sector[0],
                sector[1],
                "上涨 " + sector[3] + "   下跌 " + sector[4] + "   平盘 " + sector[5],
                noLeader(sector[6]) ? "暂无可用代表公司" : "领涨 " + leaderShort + " " + sector[7],
                tone,
                (float) Math.min(1d, Math.abs(returnValue) / 6d),
                false,
                leaderDisplay,
                leaderColor,
                sectorWeights.getOrDefault(sector[0], sectorCompanyCount(sector))));
        rows.add(
            new MarketScreenerContentV1.RowV1(
                "preview-sector-row-" + index,
                Arrays.asList(
                    sector[0],
                    sector[1],
                    "上涨 " + sector[3] + "   下跌 " + sector[4] + "   平盘 " + sector[5],
                    noLeader(sector[6]) ? "暂无可用代表公司" : "领涨 " + sector[6] + " " + sector[7]),
                tone,
                leaderName.isEmpty() ? -1 : 3,
                leaderName,
                leaderColor));
      }
      builder
          .list("板块排行", sectorColumns(), rows, "", (row, index) -> noOp())
          .heatmap("行业热力图 · 周涨跌", tiles, sectorId -> noOp())
          .footnote("");
    } else {
      int pageSize = Math.max(1, MarketScreenerViewV1.listPageCapacity(viewHeight));
      int rowCount = Math.min(PreviewCatalogSampleV1.PUBLIC_NAMES.length, pageSize);
      int pageCount = Math.max(1, (82 + pageSize - 1) / pageSize);
      List<MarketScreenerContentV1.RowV1> rows = companyRows(Math.max(1, rowCount));
      builder
          .list("行情列表 · 周涨跌", listColumns(), rows, "preview-market-row-0", (row, index) -> noOp())
          .pager(
              new MarketScreenerContentV1.PagerV1(
                  "页 1/" + pageCount, "<", ">", false, true, () -> noOp(), () -> noOp()))
          .footnote("");
    }
    return builder.build();
  }

  private static List<MarketScreenerContentV1.RowV1> companyRows(int rowCount) {
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(Math.max(0, rowCount));
    for (int index = 0; index < rowCount; index++) {
      int source = index % PreviewCatalogSampleV1.PUBLIC_NAMES.length;
      MarketScreenerContentV1.ToneV1 tone =
          !PreviewCatalogSampleV1.PUBLIC_WEEK_CHANGES[source].startsWith("-")
              ? MarketScreenerContentV1.ToneV1.POSITIVE
              : MarketScreenerContentV1.ToneV1.NEGATIVE;
      String companyName = PreviewCatalogSampleV1.PUBLIC_NAMES[source];
      rows.add(
          new MarketScreenerContentV1.RowV1(
              "preview-market-row-" + index,
              Arrays.asList(
                  companyName,
                  PreviewCatalogSampleV1.PUBLIC_SECTORS[source],
                  PreviewCatalogSampleV1.PUBLIC_PRICES[source],
                  PreviewCatalogSampleV1.PUBLIC_WEEK_CHANGES[source],
                  PreviewCatalogSampleV1.PUBLIC_ASSET_SIZES[source],
                  PreviewCatalogSampleV1.PUBLIC_STATUSES[source]),
              tone,
              0,
              companyName,
              PlayerFactionColorPresetV1.values()[
                  source % PlayerFactionColorPresetV1.values().length]
                  .displayArgb()));
    }
    return rows;
  }

  private static float percentIntensity(String text) {
    if (text == null || text.trim().isEmpty()) {
      return 0f;
    }
    try {
      double percent = Double.parseDouble(text.replace("+", "").replace("%", "").trim());
      return (float) Math.min(1d, Math.abs(percent) / 6d);
    } catch (NumberFormatException ignored) {
      return 0f;
    }
  }

  private static double sectorCompanyCount(String[] sector) {
    try {
      return Math.max(
          1d,
          Integer.parseInt(sector[3]) + Integer.parseInt(sector[4]) + Integer.parseInt(sector[5]));
    } catch (RuntimeException ignored) {
      return 1d;
    }
  }

  /** 与生产端保持同口径：行业面积优先汇总样本市值，而不是按公司家数等权。 */
  private static Map<String, Double> previewSectorHeatWeights() {
    Map<String, Double> weights = new LinkedHashMap<String, Double>();
    for (int index = 0; index < PreviewCatalogSampleV1.PUBLIC_NAMES.length; index++) {
      String sector = PreviewCatalogSampleV1.PUBLIC_SECTORS[index];
      double weight = marketCapWeight(PreviewCatalogSampleV1.PUBLIC_ASSET_SIZES[index]);
      weights.put(sector, weights.getOrDefault(sector, 0d) + weight);
    }
    return weights;
  }

  private static double marketCapWeight(String text) {
    if (text == null) {
      return 1d;
    }
    String normalized = text.trim().toUpperCase(java.util.Locale.ROOT).replace("CR", "").trim();
    double multiplier = 1d;
    if (normalized.endsWith("B")) {
      multiplier = 1_000_000_000d;
      normalized = normalized.substring(0, normalized.length() - 1).trim();
    } else if (normalized.endsWith("M")) {
      multiplier = 1_000_000d;
      normalized = normalized.substring(0, normalized.length() - 1).trim();
    } else if (normalized.endsWith("K")) {
      multiplier = 1_000d;
      normalized = normalized.substring(0, normalized.length() - 1).trim();
    }
    try {
      return Math.max(1d, Double.parseDouble(normalized) * multiplier);
    } catch (NumberFormatException ignored) {
      return 1d;
    }
  }

  private static MarketScreenerContentV1.ActionV1 action(
      String id, String label, boolean selected) {
    return new MarketScreenerContentV1.ActionV1(
        id, label, true, selected, PreviewMarketScreenerV1::noOp);
  }

  private static List<MarketScreenerContentV1.ColumnV1> listColumns() {
    return Arrays.asList(
        column("公司", 0.30f, 150, UiTextAlignment.LEFT),
        column("行业", 0.14f, 84, UiTextAlignment.LEFT),
        column("最新价", 0.11f, 68, UiTextAlignment.RIGHT),
        column("周期涨跌", 0.14f, 86, UiTextAlignment.RIGHT),
        column("资产规模", 0.14f, 90, UiTextAlignment.RIGHT),
        column("状态", 0.17f, 100, UiTextAlignment.LEFT));
  }

  private static List<MarketScreenerContentV1.ColumnV1> sectorColumns() {
    return Arrays.asList(
        column("行业", 0.26f, 120, UiTextAlignment.LEFT),
        column("周期涨跌", 0.16f, 86, UiTextAlignment.RIGHT),
        column("涨 / 跌 / 平", 0.22f, 110, UiTextAlignment.LEFT),
        column("领涨公司", 0.36f, 190, UiTextAlignment.LEFT));
  }

  private static MarketScreenerContentV1.ColumnV1 column(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new MarketScreenerContentV1.ColumnV1(header, weight, minimumWidth, alignment);
  }

  private static List<String[]> heatSectors() {
    return Arrays.asList(
        new String[] {"消费品", "-2.10%", "-2.10", "3", "3", "0", "天工集团", "-2.10%"},
        new String[] {"防务", "+1.40%", "1.40", "6", "4", "0", "德拉孔舰队系统", "+2.90%"},
        new String[] {"采矿", "+0.70%", "0.70", "18", "9", "2", "晶格材料集团", "+4.80%"},
        new String[] {"商业服务", "-0.70%", "-0.70", "3", "3", "0", "普拉克斯民生供应集团", "-0.70%"},
        new String[] {"能源加工", "-0.60%", "-0.60", "4", "11", "0", "辛达安达拉达动力", "-0.60%"},
        new String[] {"重工业", "-0.59%", "-0.59", "3", "8", "0", "奥雷利安工业集团", "+0.50%"},
        new String[] {"精炼", "+0.20%", "0.20", "8", "5", "1", "科尔文材料集团", "+1.20%"},
        new String[] {"生命科学", "+0.20%", "0.20", "5", "3", "1", "三相基因集团", "+0.20%"},
        new String[] {"物流", "-0.10%", "-0.10", "2", "6", "1", "远洋系统集团", "-0.10%"},
        new String[] {"科研服务", "+0.10%", "0.10", "4", "2", "0", "速子矢量集团", "+0.10%"},
        new String[] {"农业", "+0.06%", "0.06", "7", "6", "1", "哈尔登民生集团", "+0.30%"},
        new String[] {"未分类", "待历史", "0", "0", "0", "0", "", "-"});
  }

  private static boolean noLeader(String value) {
    return value == null || value.isEmpty() || "暂无".equals(value);
  }

  private static String compactLeaderName(String value) {
    // 热力图 tiles 较窄，只保留可识别的公司核心名；完整法定名称仍在列表与检查器中显示。
    if ("天工集团".equals(value)) {
      return "Tiangong";
    }
    if ("德拉孔舰队系统".equals(value)) {
      return "Drakon";
    }
    if ("晶格材料集团".equals(value)) {
      return "Lattice";
    }
    if ("普拉克斯民生供应集团".equals(value)) {
      return "Praxis";
    }
    if ("辛达安达拉达动力".equals(value)) {
      return "Andrada";
    }
    if ("奥雷利安工业集团".equals(value)) {
      return "Aurelian";
    }
    if ("科尔文材料集团".equals(value)) {
      return "Corvin";
    }
    if ("三相基因集团".equals(value)) {
      return "TriArc";
    }
    if ("远洋系统集团".equals(value)) {
      return "Pelagic";
    }
    if ("速子矢量集团".equals(value)) {
      return "Tachyon";
    }
    if ("哈尔登民生集团".equals(value)) {
      return "Halden";
    }
    return PreviewCopyV1.t(value);
  }

  private static void noOp() {
    return;
  }
}
