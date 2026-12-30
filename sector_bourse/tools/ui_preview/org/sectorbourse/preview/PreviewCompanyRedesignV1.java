/*
 * 职责：离屏绘制公司研究页组件化重做示意，覆盖公司筛选轨、页签、KPI 条、多空信号、覆盖证据和资讯卡片。
 * 输入/输出：工作区逻辑边界输出 Java2D 示意像素；不读取游戏、运行时、存档或正式数据。
 * 边界：只用于方案评审；资讯卡片详情弹窗与长文案尚未进入正式 UI。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 公司研究页重做预览：用指标、信号条、覆盖证据和资讯小卡片替代纯文字堆叠。 */
final class PreviewCompanyRedesignV1 {
  private PreviewCompanyRedesignV1() {}

  private static Color gain() {
    return PreviewRedesignPrimitivesV1.positiveTone();
  }

  private static Color loss() {
    return PreviewRedesignPrimitivesV1.negativeTone();
  }

  static void drawRail(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean newsView,
      long animationTimeNanos) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(
        graphics, bounds.x(), bounds.y(), bounds.width(), bounds.height());
    float pad = 6f;
    float x = bounds.x() + pad;
    float y = bounds.y() + pad;
    float width = Math.max(1f, bounds.width() - pad * 2f);
    float height = Math.max(1f, bounds.height() - pad * 2f);
    float portholeW = Math.max(0f, width - 28f);
    float portholeH = 108f;
    boolean showPorthole = height >= 430f && portholeW >= 140f;
    float portholeX = x + 14f;
    float portholeY = y + height - 14f - portholeH;
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "公司列表",
        x + 12f,
        y + 25f,
        100f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "10 家",
        x + width - 12f,
        y + 25f,
        60f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    drawSearchField(graphics, x + 10f, y + 38f, width - 20f, 32f);
    String filterMode =
        System.getProperty("sxb.preview.companyFilter", "faction").trim().toLowerCase(Locale.ROOT);
    String openPopover =
        System.getProperty("sxb.preview.companyFilterPopover", "").trim().toLowerCase(Locale.ROOT);
    boolean factionActive =
        "faction".equals(filterMode) || "both".equals(filterMode) || "faction".equals(openPopover);
    boolean industryActive =
        "industry".equals(filterMode)
            || "both".equals(filterMode)
            || "industry".equals(openPopover);
    float filterX = x + 10f;
    String[] filters = {"势力", "行业", "状态"};
    for (int index = 0; index < filters.length; index++) {
      float chipW = (width - 20f - 8f) / 3f;
      boolean active = (index == 0 && factionActive) || (index == 1 && industryActive);
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          filters[index],
          filterX,
          y + 78f,
          chipW - 2f,
          24f,
          active ? PreviewRedesignPrimitivesV1.ACCENT_SOFT : PreviewRedesignPrimitivesV1.CARD_SOFT,
          active ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.LINE_SOFT,
          active ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.MUTED,
          active);
      filterX += chipW + 4f;
    }
    float cursorY = y + 110f;
    if (factionActive) {
      drawFilterSelectionStrip(graphics, x + 10f, cursorY, width - 20f, "势力", "霸主");
      cursorY += 28f;
    }
    if (industryActive) {
      drawFilterSelectionStrip(graphics, x + 10f, cursorY, width - 20f, "行业", "采矿");
      cursorY += 28f;
    }
    String[][] companies = {
      {"科尔文材料集团", "KMC · 重工业", "上市"},
      {"晶格材料集团", "LMC · 资源", "上市"},
      {"奥雷利安工业集团", "AIG · 工业", "上市"},
      {"哈尔登民生集团", "HCL · 民生", "上市"},
      {"三相基因集团", "TGG · 生医", "上市"},
      {"速子矢量集团", "TVG · 防务", "上市"},
      {"远洋系统集团", "OSG · 物流", "上市"},
      {"深锚资源系统", "DRS · 采矿", "停牌"},
      {"天工集团", "TGG · 制造", "上市"},
      {"圣化金属合作社", "SMC · 精炼", "上市"},
      {"子午线金属集团", "MMG · 精炼", "候选"},
      {"轨道工厂制造公司", "OFW · 工业", "上市"}
    };
    Color[] colors = {
      PreviewRedesignPrimitivesV1.ACCENT,
      PreviewRedesignPrimitivesV1.PURPLE,
      PreviewRedesignPrimitivesV1.TEAL,
      new Color(0xff0a5cb0),
      new Color(0xff7c4d03),
      new Color(0xff9a3412),
      PreviewRedesignPrimitivesV1.INFO,
      PreviewRedesignPrimitivesV1.MUTED,
      PreviewRedesignPrimitivesV1.ACCENT,
      PreviewRedesignPrimitivesV1.TEAL,
      PreviewRedesignPrimitivesV1.SUBTLE,
      PreviewRedesignPrimitivesV1.PURPLE
    };
    float top = cursorY + 10f;
    float bottom = showPorthole ? portholeY - 10f : y + height - 10f;
    float rowH = 46f;
    int visible = Math.min(companies.length, Math.max(1, (int) ((bottom - top) / rowH)));
    for (int index = 0; index < visible; index++) {
      float rowY = top + index * rowH;
      if (index == 0) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
          g.setColor(PreviewRedesignPrimitivesV1.CARD_SELECTED);
          g.fill(new RoundRectangle2D.Float(x + 6f, rowY + 1f, width - 12f, rowH - 4f, 12f, 12f));
          g.setColor(new Color(0x331d4ed8));
          g.draw(
              new RoundRectangle2D.Float(x + 6.5f, rowY + 1.5f, width - 13f, rowH - 5f, 12f, 12f));
        } finally {
          g.dispose();
        }
      } else if (index > 0) {
        PreviewRedesignPrimitivesV1.panelSoft(
            graphics,
            x + 6f,
            rowY + 2f,
            width - 12f,
            rowH - 5f,
            PreviewRedesignPrimitivesV1.CARD_ALT,
            PreviewRedesignPrimitivesV1.LINE_SOFT);
      }
      PreviewRedesignPrimitivesV1.text(
          graphics,
          companies[index][0],
          x + 14f,
          rowY + 19f,
          width - 84f,
          PreviewRedesignPrimitivesV1.font(12, true),
          colors[index]);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          companies[index][1],
          x + 14f,
          rowY + 35f,
          width - 82f,
          PreviewRedesignPrimitivesV1.font(10, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
      String status = companies[index][2];
      boolean warning = "停牌".equals(status);
      boolean muted = "候选".equals(status);
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          status,
          x + width - 58f,
          rowY + 11f,
          44f,
          21f,
          warning
              ? PreviewRedesignPrimitivesV1.AMBER_SOFT
              : muted
                  ? PreviewRedesignPrimitivesV1.CHIP_GREY
                  : PreviewRedesignPrimitivesV1.GREEN_SOFT,
          null,
          warning
              ? PreviewRedesignPrimitivesV1.AMBER
              : muted ? PreviewRedesignPrimitivesV1.MUTED : PreviewRedesignPrimitivesV1.GREEN,
          false);
    }
    if (visible < companies.length) {
      float scrollX = x + width - 6f;
      PreviewRedesignPrimitivesV1.scrollbar(
          graphics,
          scrollX,
          top + 6f,
          3f,
          Math.max(30f, bottom - top - 12f),
          visible / (float) companies.length,
          0.08);
    }
    if ("faction".equals(openPopover) || "industry".equals(openPopover)) {
      drawFilterPopover(graphics, x, y, width, height, "faction".equals(openPopover));
    }
    if (showPorthole) {
      PreviewReadOnlyDataV1.paintPorthole(
          graphics, UiRect.hostBounds(portholeX, portholeY, portholeW, portholeH));
    }
  }

  private static void drawFilterSelectionStrip(
      Graphics2D graphics, float x, float y, float width, String label, String value) {
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "",
        x,
        y,
        width,
        24f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.TEXT,
        false);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.ACCENT);
      g.fill(new RoundRectangle2D.Float(x, y + 4f, 2f, 16f, 2f, 2f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x + 9f,
        y + 16f,
        62f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width - 9f,
        y + 16f,
        Math.max(24f, width - 78f),
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.ACCENT);
  }

  private static void drawFilterPopover(
      Graphics2D graphics,
      float railX,
      float railY,
      float railWidth,
      float railHeight,
      boolean faction) {
    float popX = railX + 10f;
    float popY = railY + 106f;
    float popW = Math.max(120f, railWidth - 20f);
    float popH = Math.min(226f, Math.max(120f, railY + railHeight - popY - 10f));
    PreviewRedesignPrimitivesV1.panel(
        graphics, popX + 2f, popY + 3f, popW, popH, new Color(0x1a0f172a, true), null);
    Graphics2D caret = (Graphics2D) graphics.create();
    try {
      float anchorCenter =
          faction
              ? railX + 10f + (railWidth - 20f - 8f) / 6f
              : railX + 10f + (railWidth - 20f - 8f) / 6f + (railWidth - 20f - 8f) / 3f + 4f;
      Path2D.Float pointer = new Path2D.Float();
      pointer.moveTo(anchorCenter - 5f, popY + 1f);
      pointer.lineTo(anchorCenter, popY - 4f);
      pointer.lineTo(anchorCenter + 5f, popY + 1f);
      pointer.closePath();
      caret.setColor(PreviewRedesignPrimitivesV1.CARD);
      caret.fill(pointer);
      caret.setColor(PreviewRedesignPrimitivesV1.ACCENT);
      caret.setStroke(new BasicStroke(1f));
      caret.draw(pointer);
    } finally {
      caret.dispose();
    }
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        popX,
        popY,
        popW,
        popH,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        faction ? "势力" : "行业",
        popX + 10f,
        popY + 21f,
        popW - 20f,
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.TEXT);
    String[] options =
        faction
            ? new String[] {"全部势力", "霸主", "天工联合", "速子科技", "辛达强权", "英仙座联盟", "卢德教会"}
            : new String[] {"全部行业", "采矿", "精炼", "重工业", "农业", "消费品", "物流"};
    int selectedIndex = 1;
    float optionY = popY + 34f;
    float optionH = 25f;
    int visible = Math.min(options.length, Math.max(1, (int) ((popH - 38f) / (optionH + 3f))));
    for (int index = 0; index < visible; index++) {
      float y = optionY + index * (optionH + 3f);
      boolean selected = index == selectedIndex;
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          options[index],
          popX + 6f,
          y,
          popW - 16f,
          optionH,
          selected
              ? PreviewRedesignPrimitivesV1.ACCENT_SOFT
              : PreviewRedesignPrimitivesV1.CARD_SOFT,
          selected ? PreviewRedesignPrimitivesV1.ACCENT : null,
          selected ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.MUTED,
          selected);
    }
    PreviewRedesignPrimitivesV1.scrollbar(
        graphics,
        popX + popW - 6f,
        optionY,
        3f,
        Math.max(28f, visible * (optionH + 3f) - 3f),
        visible / (float) options.length,
        0.02);
  }

  private static void drawSearchField(
      Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.CARD_SOFT);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.SUBTLE);
      g.fill(new RoundRectangle2D.Float(x + 10f, y + 11f, 9f, 9f, 10f, 10f));
      g.setColor(PreviewRedesignPrimitivesV1.CARD_SOFT);
      g.fill(new RoundRectangle2D.Float(x + 12f, y + 13f, 5f, 5f, 6f, 6f));
      g.setColor(PreviewRedesignPrimitivesV1.SUBTLE);
      g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.drawLine(
          Math.round(x + 18f), Math.round(y + 19f), Math.round(x + 22f), Math.round(y + 23f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "搜索公司 / 行业 / 势力",
        x + 30f,
        y,
        width - 40f,
        height,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE,
        0);
  }

  static void drawMain(
      Graphics2D graphics, float x, float y, float width, float height, boolean newsView) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    float pad = 8f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float tabsH = 34f;
    String section =
        newsView
            ? "news"
            : System.getProperty("sxb.preview.companySection", "overview")
                .trim()
                .toLowerCase(Locale.ROOT);
    int selectedTab;
    switch (section) {
      case "operations_assets":
      case "operations":
        selectedTab = 1;
        break;
      case "financials":
        selectedTab = 2;
        break;
      case "ownership":
        selectedTab = 3;
        break;
      case "news":
        selectedTab = 4;
        break;
      case "overview":
      default:
        selectedTab = 0;
        section = "overview";
        break;
    }
    drawTabs(graphics, innerX, innerY, innerW, tabsH, selectedTab);
    float bodyY = innerY + tabsH + gap;
    float bodyH = Math.max(200f, innerH - tabsH - gap);
    if ("news".equals(section)) {
      drawFullNewsView(graphics, innerX, bodyY, innerW, bodyH);
    } else if ("overview".equals(section)) {
      drawOverview(graphics, innerX, bodyY, innerW, bodyH);
    } else {
      drawCompanySection(graphics, innerX, bodyY, innerW, bodyH, section);
    }
  }

  private static void drawCompanySection(
      Graphics2D graphics, float x, float y, float width, float height, String section) {
    boolean financials = "financials".equals(section);
    boolean ownership = "ownership".equals(section);
    String title;
    String subtitle;
    String[][] metrics;
    String[] barLabels;
    double[] barValues;
    String[] chips;
    String trendTitle;
    String coverageTitle;
    String coverageNote;
    String[][] detailRows;
    String[][] summaryRows;
    String detailTitle;
    if (financials) {
      title = "财务";
      subtitle = "收入、成本与利润率趋势";
      metrics =
          new String[][] {
            {"月营业收入", "513.00M", "同比 +4.8%"},
            {"经营维护", "342.00M", "同比 +1.2%"},
            {"经营利润", "171.00M", "利润率 33.3%"}
          };
      barLabels = new String[] {"收入", "经营维护", "经营利润", "利润率"};
      barValues = new double[] {0.92, 0.61, 0.33, 0.74};
      chips = new String[] {"本季 +4.8%", "近四季稳定", "覆盖 6/6"};
      trendTitle = copy("季度趋势", "Quarterly Trend");
      coverageTitle = copy("覆盖证据", "Coverage Evidence");
      coverageNote = "Revenue 6/6 · OpEx 6/6";
      detailTitle = copy("季度进展", "Quarterly Progress");
      detailRows =
          new String[][] {
            {"Q1 206", "148.00M", "+3.2%"},
            {"Q2 206", "154.00M", "+4.1%"},
            {"Q3 206", "159.00M", "+5.0%"},
            {"Q4 206", "171.00M", "+7.5%"},
            {copy("滚动四季", "TTM"), "617.00M", "+8.2%"}
          };
      summaryRows =
          new String[][] {
            {copy("月营业收入", "Monthly Revenue"), "513.00M"},
            {copy("经营维护", "OpEx"), "342.00M"},
            {copy("经营利润", "Op Profit"), "171.00M"},
            {copy("利润率", "Margin"), "33.3%"}
          };
    } else if (ownership) {
      title = "股东股本";
      subtitle = "股本结构、主要股东与我的持股";
      metrics =
          new String[][] {
            {"总股本", "10.00M", "冻结于上市日"},
            {"我的持股", "120", "占比 0.0012%"},
            {"月股息", "184.00", "预估"}
          };
      barLabels = new String[] {"创始团队", "机构持股", "自由流通", "我的持股"};
      barValues = new double[] {0.52, 0.28, 0.20, 0.02};
      chips = new String[] {"创始 52%", "机构 28%", "流通 20%"};
      trendTitle = copy("股本结构", "Share Structure");
      coverageTitle = copy("主要股东", "Major Holders");
      coverageNote = "My holding 120 · Est. dividend 184.00";
      detailTitle = copy("持股明细", "Holder Detail");
      detailRows =
          new String[][] {
            {copy("创始团队", "Founders"), "5.20M sh", "52.0%"},
            {copy("机构持股", "Institutions"), "2.80M sh", "28.0%"},
            {copy("自由流通", "Free Float"), "2.00M sh", "20.0%"},
            {copy("我的持股", "My Holding"), "120 sh", "0.0012%"},
            {copy("合计", "Total"), "10.00M sh", "100.0%"}
          };
      summaryRows =
          new String[][] {
            {copy("总股本", "Shares"), "10.00M"},
            {copy("我的持股", "My Holding"), "120"},
            {copy("自由流通", "Free Float"), "20.0%"},
            {copy("月股息", "Monthly Dividend"), "184.00"}
          };
    } else {
      title = "经营资产";
      subtitle = "产能、设施利用率与供给覆盖";
      metrics =
          new String[][] {
            {"产线数量", "8", "6 个来源"},
            {"设施利用率", "78%", "较上月 +3%"},
            {"覆盖市场", "6", "观察窗口 12"}
          };
      barLabels = new String[] {"采矿设施", "精炼设施", "物流码头", "重型机械"};
      barValues = new double[] {0.84, 0.72, 0.61, 0.68};
      chips = new String[] {"铁矿石", "精炼金属", "重型机械"};
      trendTitle = copy("设施利用率", "Facility Utilization");
      coverageTitle = copy("供给与覆盖", "Supply & Coverage");
      coverageNote = "Markets 6 · Window 12";
      detailTitle = copy("设施分布", "Facility Footprint");
      detailRows =
          new String[][] {
            {copy("阿克斯尼亚", "Acharnia"), "84%", copy("4 条产线", "4 lines")},
            {copy("深锚站", "Deep Anchor"), "78%", copy("3 条产线", "3 lines")},
            {copy("奥斯提亚港", "Ostia Port"), "61%", copy("2 条产线", "2 lines")},
            {copy("风蚀中枢", "Wind-Eroded Hub"), "68%", copy("2 条产线", "2 lines")},
            {copy("其他市场", "Other markets"), "92.4%", copy("6 个市场", "6 markets")}
          };
      summaryRows =
          new String[][] {
            {copy("产线数量", "Production lines"), "8"},
            {copy("设施利用率", "Utilization"), "78%"},
            {copy("覆盖市场", "Covered Markets"), "6"},
            {copy("观察窗口", "Observation Window"), "12"}
          };
    }
    float gap = 10f;
    float headerH = 58f;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        headerH,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        title,
        x + 18f,
        y + 25f,
        180f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        subtitle,
        x + 18f,
        y + 46f,
        width - 36f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    float metricY = y + headerH + gap;
    float metricH = 72f;
    float tileW = (width - gap * 2f) / 3f;
    for (int index = 0; index < 3; index++) {
      float tileX = x + index * (tileW + gap);
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          tileX,
          metricY,
          tileW,
          metricH,
          index == 0
              ? PreviewRedesignPrimitivesV1.CARD
              : index == 1
                  ? PreviewRedesignPrimitivesV1.CARD_ALT
                  : PreviewRedesignPrimitivesV1.CARD_MINT,
          PreviewRedesignPrimitivesV1.LINE_SOFT);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          metrics[index][0],
          tileX + 14f,
          metricY + 22f,
          tileW - 28f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          metrics[index][1],
          tileX + 14f,
          metricY + 48f,
          tileW - 28f,
          PreviewRedesignPrimitivesV1.font(21, true),
          PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          metrics[index][2],
          tileX + tileW - 14f,
          metricY + 64f,
          tileW - 28f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
    float contentY = metricY + metricH + gap;
    float contentH = Math.max(260f, y + height - contentY - 4f);
    float leftW = (width - gap) * 0.60f;
    float rightW = width - gap - leftW;
    float trendH = Math.max(204f, Math.min(244f, contentH * 0.42f));
    if (trendH + gap + 180f > contentH) {
      trendH = Math.max(186f, contentH - gap - 180f);
    }
    float detailH = Math.max(170f, contentH - trendH - gap);
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        contentY,
        leftW,
        trendH,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        trendTitle,
        x + 16f,
        contentY + 25f,
        160f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    float barStartY = contentY + 46f;
    float barStep = Math.max(32f, (trendH - 54f) / barLabels.length);
    for (int index = 0; index < barLabels.length; index++) {
      float rowY = barStartY + index * barStep;
      PreviewRedesignPrimitivesV1.text(
          graphics,
          barLabels[index],
          x + 16f,
          rowY + 12f,
          leftW * 0.32f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.progressBar(
          graphics,
          x + 16f + leftW * 0.34f,
          rowY + 3f,
          leftW * 0.48f,
          8f,
          barValues[index],
          PreviewRedesignPrimitivesV1.CHIP_GREY,
          index == 0 ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.TEAL);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          String.format(Locale.ROOT, "%.0f%%", barValues[index] * 100f),
          x + leftW - 14f,
          rowY + 12f,
          52f,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.TEXT);
    }
    float detailY = contentY + trendH + gap;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        detailY,
        leftW,
        detailH,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        detailTitle,
        x + 16f,
        detailY + 25f,
        180f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    float detailStart = detailY + 42f;
    float detailStep = Math.max(34f, (detailH - 50f) / detailRows.length);
    float detailRowH = Math.max(30f, detailStep - 6f);
    for (int index = 0; index < detailRows.length; index++) {
      float rowY = detailStart + index * detailStep;
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          x + 12f,
          rowY,
          leftW - 24f,
          detailRowH,
          PreviewRedesignPrimitivesV1.CARD_SOFT,
          null);
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          detailRows[index][0],
          x + 22f,
          rowY,
          (leftW - 44f) * 0.42f,
          detailRowH,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.TEXT,
          0);
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          detailRows[index][1],
          x + 22f + (leftW - 44f) * 0.42f,
          rowY,
          (leftW - 44f) * 0.30f,
          detailRowH,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED,
          2);
      String value = detailRows[index][2];
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          value,
          x + 22f + (leftW - 44f) * 0.72f,
          rowY,
          (leftW - 44f) * 0.28f,
          detailRowH,
          PreviewRedesignPrimitivesV1.font(12, true),
          value.startsWith("+") ? gain() : PreviewRedesignPrimitivesV1.ACCENT,
          2);
    }
    float rightX = x + leftW + gap;
    float rightTopH = Math.max(198f, Math.min(226f, contentH * 0.36f));
    float rightBottomH = Math.max(176f, contentH - rightTopH - gap);
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        rightX,
        contentY,
        rightW,
        rightTopH,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        coverageTitle,
        rightX + 16f,
        contentY + 25f,
        rightW - 32f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    for (int index = 0; index < chips.length; index++) {
      float chipW = (rightW - 32f - (chips.length - 1) * 6f) / chips.length;
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          chips[index],
          rightX + 16f + index * (chipW + 6f),
          contentY + 42f,
          chipW,
          26f,
          PreviewRedesignPrimitivesV1.ACCENT_SOFT,
          null,
          PreviewRedesignPrimitivesV1.ACCENT,
          false);
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        coverageNote,
        rightX + 16f,
        contentY + 98f,
        rightW - 32f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        rightX + 16f,
        contentY + 115f,
        rightW - 32f,
        8f,
        0.924,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "92.4%",
        rightX + rightW - 16f,
        contentY + 144f,
        90f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.ACCENT);

    float rightBottomY = contentY + rightTopH + gap;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        rightX,
        rightBottomY,
        rightW,
        rightBottomH,
        PreviewRedesignPrimitivesV1.CARD_LAVENDER,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("关键摘要", "Key Snapshot"),
        rightX + 16f,
        rightBottomY + 25f,
        160f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    float summaryStart = rightBottomY + 42f;
    float summaryStep = Math.max(36f, (rightBottomH - 52f) / summaryRows.length);
    float summaryRowH = Math.max(30f, summaryStep - 8f);
    for (int index = 0; index < summaryRows.length; index++) {
      float rowY = summaryStart + index * summaryStep;
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          rightX + 12f,
          rowY,
          rightW - 24f,
          summaryRowH,
          PreviewRedesignPrimitivesV1.CARD_SOFT,
          null);
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          summaryRows[index][0],
          rightX + 24f,
          rowY,
          rightW - 150f,
          summaryRowH,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED,
          0);
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          summaryRows[index][1],
          rightX + rightW - 118f,
          rowY,
          94f,
          summaryRowH,
          PreviewRedesignPrimitivesV1.font(14, true),
          PreviewRedesignPrimitivesV1.TEXT,
          2);
    }
  }

  static void drawInspector(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    float pad = 10f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float quoteH = Math.max(150f, Math.min(184f, innerH * 0.22f));
    float holdingH = Math.max(180f, Math.min(220f, innerH * 0.27f));
    float statusH = Math.max(170f, innerH - quoteH - holdingH - gap * 2f);
    drawQuotePanel(graphics, innerX, innerY, innerW, quoteH);
    drawHoldingPanel(graphics, innerX, innerY + quoteH + gap, innerW, holdingH);
    drawStatusPanel(graphics, innerX, innerY + quoteH + holdingH + gap * 2f, innerW, statusH);
  }

  private static void drawTabs(
      Graphics2D graphics, float x, float y, float width, float height, int selected) {
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    String[] labels = {"概览", "经营资产", "财务", "股东股本", "资讯"};
    PreviewRedesignPrimitivesV1.segmented(
        graphics, labels, selected, x + 5f, y + 4f, width - 10f, height - 8f);
    float gap = 3f;
    float tabW = (width - 10f - gap * 4f) / 5f;
    Graphics2D dot = (Graphics2D) graphics.create();
    try {
      dot.setColor(PreviewRedesignPrimitivesV1.AMBER);
      float dotX = x + 5f + 4f * (tabW + gap) + tabW - 14f;
      dot.fill(new java.awt.geom.Ellipse2D.Float(dotX, y + height * 0.5f - 5f, 5f, 5f));
    } finally {
      dot.dispose();
    }
  }

  private static void drawOverview(
      Graphics2D graphics, float x, float y, float width, float height) {
    float gap = 10f;
    float metricH = Math.max(86f, Math.min(104f, height * 0.15f));
    float remaining = height - metricH - gap;
    float newsH = Math.max(232f, Math.min(316f, remaining * 0.44f));
    float middleH = Math.max(160f, remaining - newsH - gap);
    drawCompanyMetrics(graphics, x, y, width, metricH);
    float middleY = y + metricH + gap;
    float leftW = (width - gap) * 0.64f;
    float rightW = width - gap - leftW;
    drawSignalPanel(graphics, x, middleY, leftW, middleH);
    drawCoveragePanel(graphics, x + leftW + gap, middleY, rightW, middleH);
    float newsY = middleY + middleH + gap;
    drawNewsStrip(graphics, x, newsY, width, newsH);
  }

  private static void drawCompanyMetrics(
      Graphics2D graphics, float x, float y, float width, float height) {
    float gap = 8f;
    float tileW = (width - gap * 3f) / 4f;
    String[] labels = {"最新价", "市值", "月营业收入", "基本面参考"};
    String[] values = {"1,367.70", "13.68B", "513.00M", "1,688.00"};
    String[] baselines = {"↑ 0.09% 当日", "总股本 1,000 万股", "经营估计", "↑ 23.4% 空间"};
    Color[] colors = {
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.ACCENT
    };
    double[][] spark = {
      {1280, 1290, 1310, 1302, 1340, 1367.7},
      {12.8, 12.9, 13.2, 13.3, 13.5, 13.68},
      {480, 482, 496, 490, 508, 513},
      {1380, 1410, 1450, 1480, 1530, 1560}
    };
    for (int index = 0; index < 4; index++) {
      float tileX = x + index * (tileW + gap);
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          tileX,
          y,
          tileW,
          height,
          index == 0
              ? PreviewRedesignPrimitivesV1.CARD
              : index == 1
                  ? PreviewRedesignPrimitivesV1.CARD_ALT
                  : index == 2
                      ? PreviewRedesignPrimitivesV1.CARD_MINT
                      : PreviewRedesignPrimitivesV1.CARD_BLUE,
          PreviewRedesignPrimitivesV1.LINE_SOFT);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          labels[index],
          tileX + 14f,
          y + 22f,
          tileW - 84f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          values[index],
          tileX + 14f,
          y + 51f,
          tileW - 86f,
          PreviewRedesignPrimitivesV1.font(21, true),
          colors[index]);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          baselines[index],
          tileX + 14f,
          y + height - 10f,
          tileW - 88f,
          PreviewRedesignPrimitivesV1.font(11, index == 0 || index == 3),
          index == 0 ? gain() : PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.sparkline(
          graphics,
          tileX + tileW - 76f,
          y + 25f,
          60f,
          24f,
          spark[index],
          index == 3 ? PreviewRedesignPrimitivesV1.ACCENT : new Color(0xff94a3b8));
    }
  }

  private static void drawSignalPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "当前经营与估值信号",
        x + 16f,
        y + 26f,
        180f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "偏多",
        x + width - 62f,
        y + 9f,
        48f,
        22f,
        PreviewRedesignPrimitivesV1.positiveSoft(),
        null,
        gain(),
        true);
    float barX = x + 16f;
    float barY = y + 42f;
    float barW = width - 32f;
    PreviewRedesignPrimitivesV1.stackedBar(
        graphics, barX, barY, barW, 12f, new double[] {533.5, 43.2}, new Color[] {gain(), loss()});
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "多 92.5%",
        barX,
        barY + 30f,
        100f,
        PreviewRedesignPrimitivesV1.font(11, true),
        gain());
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "空 7.5%",
        barX + barW,
        barY + 30f,
        90f,
        PreviewRedesignPrimitivesV1.font(11, false),
        loss());
    drawDriverRow(graphics, x + 16f, y + 94f, width - 32f, "经营快报", "+171.00M", 0.82, gain());
    drawDriverRow(
        graphics,
        x + 16f,
        y + 128f,
        width - 32f,
        "估值空间",
        "+10.2%",
        0.62,
        PreviewRedesignPrimitivesV1.ACCENT);
    drawDriverRow(
        graphics,
        x + 16f,
        y + 162f,
        width - 32f,
        "经营利润率",
        "33.3%",
        0.66,
        PreviewRedesignPrimitivesV1.TEAL);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "经营利润率 33.3% · 6/6 来源",
        x + 16f,
        y + height - 12f,
        width - 32f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    if (height > 300f) {
      float titleY = y + 210f;
      PreviewRedesignPrimitivesV1.text(
          graphics,
          copy("季度经营利润", "Quarterly Op Profit"),
          x + 16f,
          titleY,
          width - 32f,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.MUTED);
      float baseline = y + height - 48f;
      float chartTop = titleY + 16f;
      drawQuarterBars(
          graphics,
          x + 16f,
          chartTop,
          width - 32f,
          baseline - chartTop,
          new double[] {128d, 145d, 155d, 171d},
          baseline);
    }
  }

  private static void drawQuarterBars(
      Graphics2D graphics,
      float x,
      float top,
      float width,
      float height,
      double[] values,
      float baseline) {
    double maximum = 0d;
    for (double value : values) {
      maximum = Math.max(maximum, value);
    }
    maximum = Math.max(1d, maximum);
    float gap = 18f;
    float barW = (width - gap * (values.length - 1)) / values.length;
    for (int index = 0; index < values.length; index++) {
      float barX = x + index * (barW + gap);
      float barH = Math.max(10f, height * (float) (values[index] / maximum));
      Graphics2D bar = (Graphics2D) graphics.create();
      try {
        bar.setColor(
            index == values.length - 1
                ? PreviewRedesignPrimitivesV1.ACCENT
                : new Color(0xffb5c7ef));
        bar.fill(
            new RoundRectangle2D.Float(
                barX + barW * 0.18f, baseline - barH, barW * 0.64f, barH, 8f, 8f));
      } finally {
        bar.dispose();
      }
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          String.format(Locale.ROOT, "%.0f", values[index]),
          barX + barW * 0.5f,
          baseline - barH - 6f,
          barW,
          PreviewRedesignPrimitivesV1.font(11, index == values.length - 1),
          index == values.length - 1
              ? PreviewRedesignPrimitivesV1.ACCENT
              : PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          "Q" + (index + 1),
          barX + barW * 0.5f,
          baseline + 17f,
          barW,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    }
  }

  private static void drawDriverRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value,
      double ratio,
      Color color) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 11f,
        90f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 11f,
        100f,
        PreviewRedesignPrimitivesV1.font(12, true),
        color);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, x, y + 18f, width, 5f, ratio, PreviewRedesignPrimitivesV1.LINE_SOFT, color);
  }

  private static void drawCoveragePanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "经营覆盖",
        x + 16f,
        y + 26f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "92.4%",
        x + width - 16f,
        y + 28f,
        80f,
        PreviewRedesignPrimitivesV1.font(18, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 16f,
        y + 38f,
        width - 32f,
        6f,
        0.924,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    drawSmallStat(graphics, x + 16f, y + 57f, (width - 42f) * 0.5f, "覆盖市场", "6");
    drawSmallStat(
        graphics, x + 26f + (width - 42f) * 0.5f, y + 57f, (width - 42f) * 0.5f, "观察窗口", "12");
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "主要供给",
        x + 16f,
        y + 105f,
        80f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    String[] supply = {"铁矿石", "精炼金属", "重型机械"};
    // 标签按英文实际词长等分列宽，避免中文长度算出的最小宽度在切换语言后截断。
    float chipGap = 6f;
    float supplyChipW = (width - 32f - chipGap * (supply.length - 1)) / supply.length;
    for (int index = 0; index < supply.length; index++) {
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          supply[index],
          x + 16f + index * (supplyChipW + chipGap),
          y + 112f,
          supplyChipW,
          22f,
          PreviewRedesignPrimitivesV1.CHIP_GREY,
          null,
          PreviewRedesignPrimitivesV1.MUTED,
          false);
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "覆盖市场",
        x + 16f,
        y + 144f,
        120f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    String[] markets = {"阿克斯尼亚", "深锚站", "奥斯提亚港"};
    float marketChipW = (width - 32f - chipGap * (markets.length - 1)) / markets.length;
    for (int index = 0; index < markets.length; index++) {
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          markets[index],
          x + 16f + index * (marketChipW + chipGap),
          y + 151f,
          marketChipW,
          22f,
          PreviewRedesignPrimitivesV1.ACCENT_SOFT,
          null,
          PreviewRedesignPrimitivesV1.ACCENT,
          false);
    }
    if (height > 290f) {
      PreviewRedesignPrimitivesV1.text(
          graphics,
          copy("覆盖来源", "Source Coverage"),
          x + 16f,
          y + 202f,
          width - 32f,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.MUTED);
      String[] labels = {
        copy("经营记录", "Operations"), copy("市场需求", "Demand"), copy("成本资料", "Cost data")
      };
      String[] values = {"96%", "91%", "89%"};
      double[] ratios = {0.96, 0.91, 0.89};
      for (int index = 0; index < labels.length; index++) {
        drawCoverageSourceRow(
            graphics,
            x + 16f,
            y + 220f + index * 34f,
            width - 32f,
            labels[index],
            values[index],
            ratios[index]);
      }
    }
  }

  private static void drawCoverageSourceRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value,
      double ratio) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 12f,
        width - 70f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 12f,
        56f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x,
        y + 19f,
        width,
        5f,
        ratio,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
  }

  private static void drawSmallStat(
      Graphics2D graphics, float x, float y, float width, String label, String value) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 10f,
        width,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        value,
        x,
        y + 30f,
        width,
        PreviewRedesignPrimitivesV1.font(17, true),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static void drawNewsStrip(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "近期资讯",
        x + 16f,
        y + 26f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "查看全部 →",
        x + width - 16f,
        y + 26f,
        90f,
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    String[][] cards = {
      {
        "03-26",
        copy("经营报告", "Reports"),
        copy("科尔文材料集团2026年第一季度经营快报：盈利", "Corvin Materials Q1 2026 brief: Profitable"),
        copy(
            "覆盖 6 个市场，数据覆盖率 92.4%；经营收入与产能利用率同步改善。",
            "92.4% coverage across six markets; income and utilization rose."),
        copy("盈利", "Profitable"),
        copy("2026 年第一季度", "Q1 2026")
      },
      {
        "03-24",
        copy("风险", "Risk"),
        copy("红条誓言者集结舰队，目标指向阿克斯尼亚", "Red Oath gathers fleet toward Acharnia"),
        copy(
            "远征进入准备阶段，目标市场及其产业链公司风险敞口上升。",
            "Expedition preparations raise risk for the target market."),
        copy("偏空 -0.0108%", "Bearish -0.0108%"),
        "阿克斯尼亚"
      },
      {
        "03-22",
        copy("公司行动", "Corporate"),
        copy("科尔文材料集团完成上市观察", "Corvin Materials completes listing review"),
        copy("公司进入挂牌状态，后续交易与披露按上市规则执行。", "Now listed; regular disclosures begin."),
        copy("中性", "Neutral"),
        copy("公司", "Corporate")
      }
    };
    float cardX = x + 12f;
    float cardW = width - 24f;
    float cardH = Math.max(54f, (height - 52f - 16f) / 3f);
    for (int index = 0; index < cards.length; index++) {
      drawNewsCard(
          graphics,
          cardX,
          y + 48f + index * (cardH + 8f),
          cardW,
          cardH,
          cards[index],
          false,
          index == 0);
    }
  }

  private static void drawFullNewsView(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "公司资讯",
        x + 16f,
        y + 26f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.segmented(
        graphics, new String[] {"全部", "经营", "风险", "公司行动"}, 0, x + 116f, y + 8f, 320f, 28f);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "本月",
        x + width - 74f,
        y + 10f,
        58f,
        24f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.MUTED,
        false);
    String[][] cards = {
      {
        "03-26",
        copy("经营报告", "Reports"),
        copy("科尔文材料集团2026年第一季度经营快报：盈利", "Corvin Materials Q1 2026 brief: Profitable"),
        copy(
            "公司目前覆盖 6 个市场，整体数据覆盖率 92.4%。经营收入保持增长，资产基础为 18.6B cr，总股本 10.00M 股；本报告为未审计的当前投影快照。",
            "Corvin covers six markets with 92.4% data coverage. Operating income is rising, the"
                + " asset base is 18.6B cr and shares outstanding total 10.00M; this is an"
                + " unaudited snapshot of current projections."),
        copy("盈利", "Profitable"),
        copy("2026 年第一季度", "Q1 2026")
      },
      {
        "03-24",
        copy("风险", "Risk"),
        copy("红条誓言者集结舰队，目标指向阿克斯尼亚", "Red Oath gathers fleet toward Acharnia"),
        copy(
            "原版 Intel 显示一支远征舰队正在准备封锁并尝试占领目标星球，阿克斯尼亚及当地有产业的公司面临风险敞口。行动仍可能被防御力量或谈判中止。",
            "Vanilla Intel shows an expedition preparing a blockade and potential takeover of the"
                + " target planet, creating risk exposure for Acharnia and companies with local"
                + " industry. Defenders or talks could still stop the operation."),
        copy("偏空 -0.0108%", "Bearish -0.0108%"),
        "阿克斯尼亚"
      },
      {
        "03-22",
        copy("公司行动", "Corporate"),
        copy("科尔文材料集团完成第二轮上市观察", "Corvin Materials clears second listing review"),
        copy(
            "公司完成两轮完整观察并进入挂牌交易状态。上市状态变化会先反映到公司新闻与覆盖权重，实际经营影响仍需后续营收、产能和现金流数据确认。",
            "The company completed two full reviews and entered listed trading. The status change"
                + " reaches company news and coverage weights first; operating effects still need"
                + " confirmation from revenue, capacity and cash flow data."),
        copy("中性", "Neutral"),
        copy("公司", "Corporate")
      },
      {
        "03-20",
        copy("经营", "Operations"),
        copy("阿克斯尼亚重型机械产线完成升级", "Heavy machinery line upgraded in Acharnia"),
        copy(
            "产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。对相关材料公司而言，设备投资能否转化为持续现金流比单日涨幅更重要。",
            "The upgrade raises output efficiency and investors will watch utilization and order"
                + " delivery. For materials companies, whether capex turns into recurring cash flow"
                + " matters more than the one-day move."),
        copy("偏多 +0.0160%", "Bullish +0.0160%"),
        "阿克斯尼亚"
      },
      {
        "03-18",
        copy("风险", "Risk"),
        copy("风蚀中枢护航费率上升，物流成本承压", "Escort rates rise and freight costs weigh on Wind-Eroded Hub"),
        copy(
            "区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。价格和成交会先于财报反映压力，后续仍需核对库存、航线与公司披露。",
            "Regional conflict is lifting transport and insurance costs and may stretch delivery"
                + " times. Prices and trading activity will react before statements do;"
                + " inventories, routes and company notices still need checking."),
        copy("偏空 -0.0252%", "Bearish -0.0252%"),
        "风蚀中枢"
      },
      {
        "03-15",
        copy("经营", "Operations"),
        copy("深锚站至阿克斯尼亚航线恢复", "Deep Anchor–Acharnia route resumes"),
        copy(
            "航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。市场将观察实际成交能否维持，以及库存回补是否转化为持续订单。",
            "The reopened route shortens delivery times and supports restocking, improving supply"
                + " expectations along the corridor. The market will watch whether trading holds"
                + " and restocking becomes sustained orders."),
        copy("偏多 +0.0122%", "Bullish +0.0122%"),
        "深锚站"
      },
      {
        "03-12",
        copy("公司行动", "Corporate"),
        copy("科尔文材料集团确定本期股权登记日", "Corvin Materials sets record date"),
        copy(
            "本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。登记与派息安排会进入公司行动档案，实际金额以结算记录为准。",
            "The record date is set, with 120 shares corresponding to an estimated 184.00 credits"
                + " in dividends. The event enters the corporate-action archive and final amounts"
                + " follow settlement records."),
        copy("中性", "Neutral"),
        copy("公司", "Corporate")
      },
      {
        "03-10",
        copy("风险", "Risk"),
        copy("主力精炼设施维护成本上升", "Main refinery maintenance costs climb"),
        copy(
            "阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。后续需要关注停工时长、替代供给和公司是否调整产量或售价。",
            "Maintenance spending at the Acharnia refinery has increased and quarterly margin"
                + " expectations were cut. Watch downtime, substitute supply and whether the"
                + " company adjusts output or prices."),
        copy("偏空 -0.0084%", "Bearish -0.0084%"),
        "阿克斯尼亚"
      }
    };
    float top = y + 51f;
    float gap = 8f;
    float bottom = y + height - 10f;
    // 英文正文更长，完整三行并让卡片自然增高；不靠省略号伪装完整文案。
    float cardH = 118f;
    float scrollbarX = x + width - 7f;
    int visibleCards = 0;
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x + 6f, top + 12f, x + 6f, bottom - 8f, PreviewRedesignPrimitivesV1.LINE_SOFT);
    for (int index = 0; index < cards.length; index++) {
      float cardY = top + index * (cardH + gap);
      if (cardY + cardH > bottom) {
        break;
      }
      Graphics2D node = (Graphics2D) graphics.create();
      try {
        node.setColor(
            index == 0 ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.SUBTLE);
        node.fill(new java.awt.geom.Ellipse2D.Float(x + 3.5f, cardY + 15f, 6f, 6f));
      } finally {
        node.dispose();
      }
      drawNewsCard(graphics, x + 14f, cardY, width - 32f, cardH, cards[index], true, index == 0);
      visibleCards++;
    }
    PreviewRedesignPrimitivesV1.scrollbar(
        graphics,
        scrollbarX,
        top + 4f,
        3f,
        Math.max(40f, bottom - top - 8f),
        visibleCards / (float) cards.length,
        0.08);
  }

  private static void drawNewsCard(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      String[] card,
      boolean full,
      boolean hovered) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(
          hovered
              ? PreviewRedesignPrimitivesV1.CARD_SELECTED
              : PreviewRedesignPrimitivesV1.CARD_SOFT);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(hovered ? new Color(0x551d4ed8) : PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
    } finally {
      g.dispose();
    }
    boolean risk = "风险".equals(card[1]) || "Risk".equals(card[1]);
    boolean report = "经营报告".equals(card[1]) || "Reports".equals(card[1]);
    Color catColor =
        report
            ? PreviewRedesignPrimitivesV1.TEAL
            : risk ? PreviewRedesignPrimitivesV1.AMBER : PreviewRedesignPrimitivesV1.ACCENT;
    Color catSoft =
        report
            ? PreviewRedesignPrimitivesV1.CARD_ALT
            : risk
                ? PreviewRedesignPrimitivesV1.AMBER_SOFT
                : PreviewRedesignPrimitivesV1.ACCENT_SOFT;
    float categoryChipW = full ? 74f : 66f;
    PreviewRedesignPrimitivesV1.chip(
        graphics, card[1], x + 10f, y + 10f, categoryChipW, 21f, catSoft, null, catColor, true);
    float headlineX = x + 10f + categoryChipW + 8f;
    PreviewRedesignPrimitivesV1.text(
        graphics,
        card[2],
        headlineX,
        y + 25f,
        Math.max(150f, width - (headlineX - x) - 76f),
        PreviewRedesignPrimitivesV1.font(full ? 14 : 12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        card[0],
        x + width - 12f,
        y + 24f,
        60f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    float rightMetaWidth = full ? 140f : 122f;
    float summaryWidth = Math.max(120f, width - (headlineX - x) - rightMetaWidth - 18f);
    int summaryLines = full ? 3 : 1;
    java.util.List<String> bodyLines =
        PreviewRedesignPrimitivesV1.lines(
            graphics,
            card[3],
            PreviewRedesignPrimitivesV1.font(full ? 12 : 11, false),
            summaryWidth,
            summaryLines);
    for (int index = 0; index < bodyLines.size(); index++) {
      PreviewRedesignPrimitivesV1.text(
          graphics,
          bodyLines.get(index),
          headlineX,
          y + (full ? 48f : 43f) + index * 15f,
          summaryWidth,
          PreviewRedesignPrimitivesV1.font(full ? 12 : 11, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
    boolean positive = card[4].startsWith("偏多") || card[4].startsWith("Bullish");
    boolean negative = card[4].startsWith("偏空") || card[4].startsWith("Bearish");
    Color impactColor = positive ? gain() : negative ? loss() : PreviewRedesignPrimitivesV1.MUTED;
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        card[4],
        x + width - 14f,
        y + (full ? 47f : 43f),
        rightMetaWidth,
        PreviewRedesignPrimitivesV1.font(11, true),
        impactColor);
    if (full) {
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          card[5],
          x + width - 14f,
          y + height - 10f,
          100f,
          PreviewRedesignPrimitivesV1.font(10, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          "›",
          x + width - 14f,
          y + height * 0.5f + 6f,
          16f,
          PreviewRedesignPrimitivesV1.font(18, false),
          PreviewRedesignPrimitivesV1.ACCENT);
    }
  }

  private static void drawQuotePanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "交易快照",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "可交易",
        x + width - 68f,
        y + 10f,
        54f,
        22f,
        PreviewRedesignPrimitivesV1.GREEN_SOFT,
        null,
        PreviewRedesignPrimitivesV1.GREEN,
        false);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "1,367.70",
        x + 14f,
        y + 58f,
        width - 100f,
        PreviewRedesignPrimitivesV1.font(22, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "↑ 0.09%",
        x + width - 14f,
        y + 55f,
        82f,
        PreviewRedesignPrimitivesV1.font(12, true),
        gain());
    drawKeyValue(graphics, x + 14f, y + 76f, (width - 38f) * 0.5f, "买价", "1,367.10");
    drawKeyValue(
        graphics, x + 24f + (width - 38f) * 0.5f, y + 76f, (width - 38f) * 0.5f, "卖价", "1,368.30");
    drawKeyValue(graphics, x + 14f, y + 104f, (width - 38f) * 0.5f, "价差", "1.20");
    drawKeyValue(
        graphics, x + 24f + (width - 38f) * 0.5f, y + 104f, (width - 38f) * 0.5f, "市场时点", "12:21");
    drawButton(
        graphics,
        "进入交易",
        x + 14f,
        y + height - 34f,
        width - 28f,
        26f,
        PreviewRedesignPrimitivesV1.ACCENT,
        Color.WHITE,
        true);
  }

  private static void drawHoldingPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_MINT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "我的持仓",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "120 股",
        x + width - 14f,
        y + 27f,
        80f,
        PreviewRedesignPrimitivesV1.font(16, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 14f,
        y + 38f,
        width - 28f,
        6f,
        0.18,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    drawKeyValue(graphics, x + 14f, y + 58f, (width - 38f) * 0.5f, "成本", "1,260.00");
    drawKeyValue(
        graphics, x + 24f + (width - 38f) * 0.5f, y + 58f, (width - 38f) * 0.5f, "市值", "164.12K");
    drawKeyValue(graphics, x + 14f, y + 86f, (width - 38f) * 0.5f, "浮盈", "+12.92K");
    drawKeyValue(
        graphics, x + 24f + (width - 38f) * 0.5f, y + 86f, (width - 38f) * 0.5f, "月股息", "184.00");
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "占总股本 0.0012%",
        x + 14f,
        y + height - 14f,
        width - 28f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
  }

  private static void drawStatusPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "公司状态",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "正常上市",
        x + width - 82f,
        y + 10f,
        68f,
        22f,
        PreviewRedesignPrimitivesV1.GREEN_SOFT,
        null,
        PreviewRedesignPrimitivesV1.GREEN,
        false);
    drawKeyValue(graphics, x + 14f, y + 50f, width - 28f, "生命周期", "活跃");
    drawKeyValue(graphics, x + 14f, y + 78f, width - 28f, "总股本", "10.00M 股");
    drawKeyValue(graphics, x + 14f, y + 106f, width - 28f, "上市日期", "206-03-22");
    drawKeyValue(graphics, x + 14f, y + 134f, width - 28f, "覆盖市场", "6");
    drawKeyValue(graphics, x + 14f, y + 162f, width - 28f, "观察窗口", "12");
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "数据覆盖",
        x + 14f,
        y + 199f,
        80f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "92.4%",
        x + width - 14f,
        y + 199f,
        70f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 14f,
        y + 207f,
        width - 28f,
        6f,
        0.924,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    if (height > 310f) {
      PreviewRedesignPrimitivesV1.text(
          graphics,
          copy("覆盖明细", "Coverage Detail"),
          x + 14f,
          y + 238f,
          width - 28f,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.MUTED);
      String[] labels = {
        copy("经营数据", "Operations"),
        copy("商品价格", "Prices"),
        copy("风险事件", "Risk events"),
        copy("市场覆盖", "Markets")
      };
      String[] values = {"96%", "91%", "88%", "94%"};
      double[] ratios = {0.96, 0.91, 0.88, 0.94};
      for (int index = 0; index < labels.length; index++) {
        drawCoverageSourceRow(
            graphics,
            x + 14f,
            y + 256f + index * 34f,
            width - 28f,
            labels[index],
            values[index],
            ratios[index]);
      }
    }
    if (height > 190f) {
      drawButton(
          graphics,
          "查看全部公告",
          x + 14f,
          y + height - 34f,
          width - 28f,
          26f,
          PreviewRedesignPrimitivesV1.CARD_SOFT,
          PreviewRedesignPrimitivesV1.ACCENT,
          false);
    }
  }

  private static void drawKeyValue(
      Graphics2D graphics, float x, float y, float width, String label, String value) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 12f,
        width * 0.54f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 14f,
        width * 0.46f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x, y + 21f, x + width, y + 21f, PreviewRedesignPrimitivesV1.LINE_SOFT);
  }

  private static void drawButton(
      Graphics2D graphics,
      String label,
      float x,
      float y,
      float width,
      float height,
      Color fill,
      Color textColor,
      boolean filled) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(fill);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(filled ? fill : PreviewRedesignPrimitivesV1.LINE);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      PreviewRedesignPrimitivesV1.textBox(
          g,
          label,
          x + 6f,
          y,
          width - 12f,
          height,
          PreviewRedesignPrimitivesV1.font(11, true),
          textColor,
          1);
    } finally {
      g.dispose();
    }
  }

  private static String copy(String zhHans, String enUs) {
    return PreviewCopyV1.english() ? enUs : zhHans;
  }
}
