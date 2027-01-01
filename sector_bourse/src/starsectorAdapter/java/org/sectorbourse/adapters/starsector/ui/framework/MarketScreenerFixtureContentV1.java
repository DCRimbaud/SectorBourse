/*
 * 职责：为行情页列表、行业/公司热力图、排行浮层和右侧市场检查器提供唯一一份确定性 Content。
 * 数据流：生产证据场景与离线预览共用本夹具，动作 ID 走真实 sxb.market.* 契约，像素由生产 View 绘制。
 * 不变量：样本公司与目录口径一致；列表、热力图和检查器字段完整；不读取游戏、存档或运行时快照。
 * 边界：只提供展示夹具，不代表实机市场真值；真实预算和动作仍由生产 Presenter/Session 注入。
 * 失败语义：动作出口为空时留在无副作用夹具路径；布局、控件登记或文本越界由共享门禁直接失败。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 行情筛选器、热力图、排行和检查器的生产/预览共享夹具。 */
public final class MarketScreenerFixtureContentV1 {
  /** 夹具覆盖的三种真实页面状态。 */
  public enum ModeV1 {
    LIST,
    SECTOR_HEATMAP,
    COMPANY_HEATMAP
  }

  // 样本行与预览目录保持一致；生产证据与离线预览共用同一批展示数值，不代表运行时市场真值。
  private static final String[] PUBLIC_NAMES = {
    "晶格材料集团",
    "圣化金属合作社",
    "德拉孔舰队系统",
    "科尔文材料集团",
    "奥雷利安工业集团",
    "哈尔登民生集团",
    "三相基因集团",
    "速子矢量集团",
    "远洋系统集团",
    "德墨忒尔农业集团",
    "子午线金属集团",
    "萨耳珀东工业集团",
    "辛达安达拉达动力",
    "普拉克斯民生供应集团",
    "天佑丰收信托",
    "自由农户合作社",
    "边疆材料集团",
    "轨道工厂制造公司",
    "深锚资源系统",
    "天工集团",
    "流光工坊集团",
    "诺维斯民生集团",
    "钯金材料集团",
    "维拉工业集团"
  };

  private static final String[] PUBLIC_SECTORS = {
    "采矿", "采矿", "防务", "采矿", "重工业",
    "农业", "生命科学", "科研服务", "物流", "农业",
    "精炼", "重工业", "能源加工", "商业服务", "农业",
    "农业", "精炼", "重工业", "采矿", "消费品",
    "消费品", "农业", "采矿", "重工业"
  };

  private static final String[] PUBLIC_PRICES = {
    "1692.00", "1143.00", "1411.50", "1367.70", "1596.00",
    "1122.00", "1329.00", "1236.00", "880.50", "948.00",
    "1186.50", "1537.50", "1264.50", "834.00", "1041.00",
    "717.00", "1068.00", "1479.00", "1026.00", "1444.50",
    "879.00", "936.00", "1113.00", "1255.50"
  };

  private static final String[] PUBLIC_WEEK_CHANGES = {
    "+4.80%", "+3.60%", "+2.90%", "+1.20%", "+0.50%",
    "+0.30%", "+0.20%", "+0.10%", "-0.10%", "-0.20%",
    "-0.30%", "-0.40%", "-0.60%", "-0.70%", "-0.80%",
    "-0.90%", "-1.10%", "-1.30%", "-1.60%", "-2.10%",
    "-2.20%", "-2.30%", "-2.40%", "-2.50%"
  };

  private static final String[] PUBLIC_ASSET_SIZES = {
    "16.92B cr", "11.43B cr", "14.12B cr", "13.68B cr", "15.96B cr",
    "11.22B cr", "13.29B cr", "12.36B cr", "8.81B cr", "9.48B cr",
    "11.87B cr", "15.38B cr", "12.65B cr", "8.34B cr", "10.41B cr",
    "7.17B cr", "10.68B cr", "14.79B cr", "10.26B cr", "14.45B cr",
    "8.79B cr", "9.36B cr", "11.13B cr", "12.56B cr"
  };

  private static final String[] PUBLIC_STATUSES = {
    "可交易", "可交易", "可交易", "可交易 · 持仓", "可交易",
    "可交易", "可交易", "可交易", "可交易", "可交易",
    "可交易", "可交易", "可交易", "可交易 · 委托", "可交易",
    "可交易", "可交易", "可交易", "已暂停", "可交易",
    "可交易", "可交易", "可交易", "可交易"
  };

  private MarketScreenerFixtureContentV1() {}

  /** 构造共享市场检查器；真实动作路由由调用方注入，预览可传无副作用出口。 */
  public static ReadOnlyDataContentV1 inspectorContent(Consumer<String> actionSink) {
    final Consumer<String> actionsPort =
        actionSink == null ? MarketScreenerFixtureContentV1::ignoreAction : actionSink;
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
    String protagonistName = "晶格材料集团";
    String protagonistDetail = "晶格材料集团 - 采矿 - 有机物、矿石";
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
            "行情快照",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    "最新价", "1692.00", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    "今日", "+2.10%", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    "周涨跌", "+4.80%", ReadOnlyDataContentV1.ToneV1.POSITIVE))));
    blocks.add(
        ReadOnlyDataContentV1.table(
            "买卖报价",
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1("买价", 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1("卖价", 1f, 54, UiTextAlignment.RIGHT),
                new ReadOnlyDataContentV1.ColumnV1("价差", 1f, 54, UiTextAlignment.RIGHT)),
            Collections.singletonList(
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-quote",
                    Arrays.asList("112.72", "112.88", "0.16"),
                    ReadOnlyDataContentV1.ToneV1.TEXT)),
            "",
            null));
    blocks.add(
        ReadOnlyDataContentV1.table(
            "公司与持仓",
            Arrays.asList(
                new ReadOnlyDataContentV1.ColumnV1("项目", 0.52f, 92, UiTextAlignment.LEFT),
                new ReadOnlyDataContentV1.ColumnV1("数据", 0.48f, 92, UiTextAlignment.RIGHT)),
            Arrays.asList(
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-cap",
                    Arrays.asList("当前市值", "9.15M cr"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-coverage",
                    Arrays.asList("覆盖市场", "6"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-observed",
                    Arrays.asList("最近更新", "206-03-05"),
                    ReadOnlyDataContentV1.ToneV1.MUTED),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-position",
                    Arrays.asList("当前持仓", "0"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-orders",
                    Arrays.asList("活动委托", "0"),
                    ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.RowV1(
                    "preview-market-status",
                    Arrays.asList("市场状态", "可交易"),
                    ReadOnlyDataContentV1.ToneV1.INFO)),
            "",
            null));
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-enter-trade",
            "进入交易",
            true,
            false,
            () -> actionsPort.accept("sxb.select-market:instrument-0")));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-watchlist",
            "加入自选",
            true,
            false,
            () -> actionsPort.accept("sxb.watchlist.toggle")));
    blocks.add(ReadOnlyDataContentV1.actionList("", actions));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  /** 构造列表、行业热力图或公司热力图；中文夹具经跨后端显示文本端口翻译。 */
  public static MarketScreenerContentV1 create(
      ModeV1 mode, int viewHeight, Consumer<String> actionSink) {
    return create(mode, viewHeight, actionSink, value -> value);
  }

  /**
   * 构造指定市场页面状态；{@code compactLeader} 只负责热力图窄瓦片里的代表公司显示名。
   *
   * <p>面板、列表、滚动范围、动作 ID 和列结构全部共享；预览只额外注入紧凑英文公司短名，生产证据传恒等映射。
   */
  public static MarketScreenerContentV1 create(
      ModeV1 mode,
      int viewHeight,
      Consumer<String> actionSink,
      Function<String, String> compactLeader) {
    ModeV1 checkedMode = mode == null ? ModeV1.LIST : mode;
    final Consumer<String> actionsPort =
        actionSink == null ? MarketScreenerFixtureContentV1::ignoreAction : actionSink;
    Function<String, String> compactLeaderPort =
        compactLeader == null ? value -> value : compactLeader;
    boolean heatmap = checkedMode != ModeV1.LIST;
    boolean companyHeatmap = checkedMode == ModeV1.COMPANY_HEATMAP;
    MarketScreenerContentV1.ViewV1 selectedView =
        heatmap ? MarketScreenerContentV1.ViewV1.HEATMAP : MarketScreenerContentV1.ViewV1.LIST;
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    if (heatmap) {
      toolbar.add(
          screenerAction(
              "market-heat-scope-industry",
              "行业",
              !companyHeatmap,
              "sxb.market.heatmap.industry",
              actionsPort));
      toolbar.add(
          screenerAction(
              "market-heat-scope-company",
              "公司",
              companyHeatmap,
              "sxb.market.heatmap.company",
              actionsPort));
      if (companyHeatmap) {
        toolbar.add(
            screenerAction(
                "market-industry-filter",
                "行业筛选",
                false,
                "sxb.market.industry.filter",
                actionsPort));
      }
      toolbar.add(
          screenerAction(
              "market-open-ranking",
              companyHeatmap ? "公司排行" : "板块排行",
              false,
              "sxb.market.ranking.open",
              actionsPort));
    }
    toolbar.add(
        screenerAction("market-sort-change", "涨跌", true, "sxb.market.sort.change", actionsPort));
    toolbar.add(
        screenerAction("market-sort-cap", "市值", false, "sxb.market.sort.market_cap", actionsPort));
    toolbar.add(
        screenerAction(
            "market-group-faction", "势力", false, "sxb.market.group.faction", actionsPort));
    toolbar.add(
        screenerAction("market-period", "周涨跌 >", false, "sxb.market.period.cycle", actionsPort));
    MarketScreenerContentV1.BuilderV1 builder =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(
                selectedView, index -> actionsPort.accept("sxb.market.screener.view:" + index))
            .toolbar(toolbar)
            .summary(
                "82 家上市公司   上涨 51   下跌 27   平盘 4   待历史 0",
                "观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%   采矿 +0.70%   "
                    + "商业服务 -0.70%   能源加工 -0.60%   重工业 -0.59%")
            .breadth(51, 27, 4)
            .emptyMessage("当前筛选没有可比较的公司。");
    if (companyHeatmap) {
      // 公司模式展示完整样本集合；与正式运行共用固定视口策略，把全部色块压进当前面板，
      // 避免预览仍按旧的无限增长滚动方式生成与游戏内不同的布局。
      int rowCount = PUBLIC_NAMES.length;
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
      MarketScreenerContentV1.CompanyCardV1 companyCard = null;
      if (!rows.isEmpty()) {
        MarketScreenerContentV1.RowV1 selected = rows.get(0);
        List<String> cells = selected.cells();
        int nameColor = PlayerFactionColorPresetV1.values()[0].displayArgb();
        List<MarketScreenerContentV1.CardMetricV1> metrics =
            Arrays.asList(
                new MarketScreenerContentV1.CardMetricV1(
                    "最新价", cells.get(2), MarketScreenerContentV1.ToneV1.TEXT),
                new MarketScreenerContentV1.CardMetricV1("周期涨跌", cells.get(3), selected.tone()),
                new MarketScreenerContentV1.CardMetricV1(
                    "资产规模", cells.get(4), MarketScreenerContentV1.ToneV1.TEXT),
                new MarketScreenerContentV1.CardMetricV1(
                    "状态", cells.get(5), MarketScreenerContentV1.ToneV1.MUTED));
        // 公司热力浮卡承接原右侧“公司与持仓”表；预览样本与真实 Presenter
        // 使用同一详情分区结构，避免截图只展示主指标却漏掉持仓与覆盖信息。
        List<MarketScreenerContentV1.CardMetricV1> companyDetails =
            Arrays.asList(
                new MarketScreenerContentV1.CardMetricV1(
                    "当前市值", "9.15M cr", MarketScreenerContentV1.ToneV1.TEXT),
                new MarketScreenerContentV1.CardMetricV1(
                    "覆盖市场", "6", MarketScreenerContentV1.ToneV1.TEXT),
                new MarketScreenerContentV1.CardMetricV1(
                    "最近更新", "206-03-05", MarketScreenerContentV1.ToneV1.MUTED),
                new MarketScreenerContentV1.CardMetricV1(
                    "当前持仓", "0", MarketScreenerContentV1.ToneV1.TEXT),
                new MarketScreenerContentV1.CardMetricV1(
                    "活动委托", "0", MarketScreenerContentV1.ToneV1.TEXT));
        companyCard =
            new MarketScreenerContentV1.CompanyCardV1(
                selected.rowId(),
                cells.get(0),
                nameColor,
                cells.get(1),
                metrics,
                "公司与持仓",
                companyDetails,
                "进入交易",
                () -> actionsPort.accept("sxb.select-market:" + selected.rowId()),
                "加入自选",
                false,
                () -> actionsPort.accept("sxb.watchlist.toggle"),
                "关闭",
                () -> actionsPort.accept("sxb.market.company.card.close"),
                0.68f,
                0.06f,
                (normalizedX, normalizedY) -> {});
      }
      builder
          .list(
              "公司排行",
              listColumns(),
              rows,
              rowCount == 0 ? "" : rows.get(0).rowId(),
              (row, index) -> actionsPort.accept("sxb.market.screener.select:" + row.rowId()))
          .heatmap(
              "公司热力图 · 周涨跌",
              tiles,
              tileId -> actionsPort.accept("sxb.market.screener.select:" + tileId))
          .heatmapFitsViewport(true)
          .companyCard(companyCard)
          .footnote("");
    } else if (heatmap) {
      List<String[]> sectors = heatSectors();
      Map<String, Double> sectorWeights = sectorHeatWeights();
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
        String leaderShort = leaderName.isEmpty() ? "" : compactLeaderPort.apply(leaderName);
        String leaderDisplay = leaderShort == null ? "" : leaderShort;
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
          .list(
              "板块排行",
              sectorColumns(),
              rows,
              "",
              (row, index) -> actionsPort.accept("sxb.market.screener.sector:" + row.rowId()))
          .heatmap(
              "行业热力图 · 周涨跌",
              tiles,
              sectorId -> actionsPort.accept("sxb.market.screener.sector:" + sectorId))
          .footnote("");
    } else {
      int pageSize = Math.max(1, MarketScreenerViewV1.listPageCapacity(viewHeight));
      int rowCount = Math.min(PUBLIC_NAMES.length, pageSize);
      int pageCount = Math.max(1, (82 + pageSize - 1) / pageSize);
      List<MarketScreenerContentV1.RowV1> rows = companyRows(Math.max(1, rowCount));
      builder
          .list(
              "行情列表 · 周涨跌",
              listColumns(),
              rows,
              "preview-market-row-0",
              (row, index) -> actionsPort.accept("sxb.market.screener.select:" + row.rowId()))
          .pager(
              new MarketScreenerContentV1.PagerV1(
                  "页 1/" + pageCount,
                  "<",
                  ">",
                  false,
                  true,
                  () -> actionsPort.accept("sxb.market.screener.page.previous"),
                  () -> actionsPort.accept("sxb.market.screener.page.next")))
          .footnote("");
    }
    return builder.build();
  }

  private static List<MarketScreenerContentV1.RowV1> companyRows(int rowCount) {
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(Math.max(0, rowCount));
    for (int index = 0; index < rowCount; index++) {
      int source = index % PUBLIC_NAMES.length;
      MarketScreenerContentV1.ToneV1 tone =
          !PUBLIC_WEEK_CHANGES[source].startsWith("-")
              ? MarketScreenerContentV1.ToneV1.POSITIVE
              : MarketScreenerContentV1.ToneV1.NEGATIVE;
      String companyName = PUBLIC_NAMES[source];
      rows.add(
          new MarketScreenerContentV1.RowV1(
              "preview-market-row-" + index,
              Arrays.asList(
                  companyName,
                  PUBLIC_SECTORS[source],
                  PUBLIC_PRICES[source],
                  PUBLIC_WEEK_CHANGES[source],
                  PUBLIC_ASSET_SIZES[source],
                  PUBLIC_STATUSES[source]),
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
  private static Map<String, Double> sectorHeatWeights() {
    Map<String, Double> weights = new LinkedHashMap<String, Double>();
    for (int index = 0; index < PUBLIC_NAMES.length; index++) {
      String sector = PUBLIC_SECTORS[index];
      double weight = marketCapWeight(PUBLIC_ASSET_SIZES[index]);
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

  private static MarketScreenerContentV1.ActionV1 screenerAction(
      String id, String label, boolean selected, String route, final Consumer<String> actionSink) {
    return new MarketScreenerContentV1.ActionV1(
        id, label, true, selected, () -> actionSink.accept(route));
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

  private static void ignoreAction(String actionId) {
    return;
  }
}
