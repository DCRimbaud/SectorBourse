/*
 * 职责：离屏绘制订单页组件化重做示意，包含 KPI 条、筛选分段、委托卡片、悬停详情浮层、执行节奏和委托检查器。
 * 输入/输出：工作区逻辑边界输出 Java2D 示意像素；不读取游戏、运行时、存档或正式数据。
 * 边界：只用于方案评审；悬停浮层是静态示意，不代表正式 UI 已接入输入路由。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;

/** 订单页重做预览：用可扫描卡片替代整排文字表格，悬停详情放统一深色浮层。 */
final class PreviewOrdersRedesignV1 {
  private PreviewOrdersRedesignV1() {}

  private static Color gain() {
    return PreviewRedesignPrimitivesV1.positiveTone();
  }

  private static Color loss() {
    return PreviewRedesignPrimitivesV1.negativeTone();
  }

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    float pad = 8f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float metricH = Math.max(84f, Math.min(92f, innerH * 0.11f));
    float filterH = 40f;
    boolean history = Boolean.getBoolean("sxb.preview.ordersHistory");
    float batchH = history ? 0f : Math.max(136f, Math.min(168f, innerH * 0.20f));
    float listH = Math.max(260f, innerH - metricH - filterH - batchH - gap * (history ? 2f : 3f));
    drawMetricStrip(graphics, innerX, innerY, innerW, metricH, history);
    float filterY = innerY + metricH + gap;
    drawFilterBar(graphics, innerX, filterY, innerW, filterH, history);
    float listY = filterY + filterH + gap;
    drawOrderCards(graphics, innerX, listY, innerW, listH, history);
    if (!history) {
      float batchY = listY + listH + gap;
      drawExecutionRhythm(
          graphics, innerX, batchY, innerW, Math.max(120f, innerH - (batchY - innerY)));
    }
  }

  static void drawInspector(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    boolean history = Boolean.getBoolean("sxb.preview.ordersHistory");
    float pad = 10f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float detailsH = Math.max(194f, Math.min(212f, innerH * 0.25f));
    float chartH =
        history
            ? Math.max(220f, Math.min(250f, innerH * 0.28f))
            : Math.max(210f, Math.min(234f, innerH * 0.26f));
    float constraintH = history ? 204f : 190f;
    float actionGap = 10f;
    float actionH = 32f;
    float slicesH =
        Math.max(118f, innerH - detailsH - chartH - constraintH - gap * 3f - actionGap - actionH);
    drawSelectedOrderDetails(graphics, innerX, innerY, innerW, detailsH);
    drawOrderPriceChart(graphics, innerX, innerY + detailsH + gap, innerW, chartH);
    drawExecutionConstraints(
        graphics, innerX, innerY + detailsH + chartH + gap * 2f, innerW, constraintH, history);
    float slicesY = innerY + detailsH + chartH + constraintH + gap * 3f;
    drawSliceHistory(graphics, innerX, slicesY, innerW, slicesH, history);
    drawOrderActions(graphics, innerX, innerY + innerH - actionH, innerW, actionH, history);
  }

  private static void drawMetricStrip(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
    float gap = 8f;
    float tileW = (width - gap * 3f) / 4f;
    String[] labels =
        history
            ? new String[] {"历史委托", "已完成", "已撤销", "已过期"}
            : new String[] {"活动委托", "冻结资金", "今日成交", "需要关注"};
    String[] values =
        history
            ? new String[] {"126 笔", "4 笔", "2 笔", "1 笔"}
            : new String[] {"7 笔", "12.45K cr", "4 笔", "1 笔"};
    String[] baselines =
        history
            ? new String[] {"只读", "已结算", "已释放", "已过期"}
            : new String[] {"可撤 5 笔", "订单预占", "成交额 8.64K", "价格触发"};
    Color[] valueColors = {
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.TEXT,
      PreviewRedesignPrimitivesV1.AMBER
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
              ? PreviewRedesignPrimitivesV1.CARD_BLUE
              : index == 1
                  ? PreviewRedesignPrimitivesV1.CARD_ALT
                  : index == 2
                      ? PreviewRedesignPrimitivesV1.CARD_MINT
                      : PreviewRedesignPrimitivesV1.CARD_SAND,
          PreviewRedesignPrimitivesV1.LINE_SOFT);
      float textX = tileX + 14f;
      PreviewRedesignPrimitivesV1.text(
          graphics,
          labels[index],
          textX,
          y + 22f,
          tileW - 32f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          values[index],
          textX,
          y + 50f,
          tileW - 28f,
          PreviewRedesignPrimitivesV1.font(22, true),
          valueColors[index]);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          baselines[index],
          tileX + tileW - 14f,
          y + height - 12f,
          tileW - 28f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static void drawFilterBar(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.segmented(
        graphics, new String[] {"活动", "历史"}, history ? 1 : 0, x + 8f, y + 6f, 136f, height - 12f);
    float chipX = x + 156f;
    String[] filters =
        history
            ? new String[] {"全部 126", "已成交 4", "已撤销 2", "已过期 1"}
            : new String[] {"全部 7", "可撤 5", "分批 4", "待触发 3", "异常 1"};
    for (int index = 0; index < filters.length; index++) {
      boolean selected = index == 0;
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          filters[index],
          chipX,
          y + 7f,
          index == filters.length - 1 ? 66f : 76f,
          height - 14f,
          selected
              ? PreviewRedesignPrimitivesV1.ACCENT_SOFT
              : PreviewRedesignPrimitivesV1.CARD_SOFT,
          selected ? new Color(0x551d4ed8) : PreviewRedesignPrimitivesV1.LINE_SOFT,
          selected ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.MUTED,
          selected);
      chipX += index == filters.length - 1 ? 70f : 80f;
    }
    float searchW = Math.min(210f, Math.max(140f, x + width - chipX - 110f));
    float searchX = x + width - searchW - 92f;
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "搜索公司 / 类型",
        searchX,
        y + 7f,
        searchW,
        height - 14f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.SUBTLE,
        false);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "最近",
        x + width - 84f,
        y + 7f,
        68f,
        height - 14f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.MUTED,
        false);
  }

  private static void drawOrderCards(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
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
        history ? "历史委托" : "活动委托",
        x + 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        history ? "126" : "7",
        x + 82f,
        y + 10f,
        30f,
        23f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.SUBTLE,
        false);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        history ? "只读" : "悬停查看详情",
        x + width - 16f,
        y + 26f,
        130f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE);

    String[][] rows =
        history
            ? new String[][] {
              {
                "买入",
                "天工集团",
                "限价",
                "40 / 40",
                "91.20",
                "已成交",
                "分批 5/5",
                copy("成交额 3.65K", "Filled 3.65K")
              },
              {
                "卖出",
                "哈尔登民生集团",
                "止损",
                "25 / 25",
                "74.80",
                "已撤销",
                "基础止损",
                copy("撤回 1.87K", "Released 1.87K")
              },
              {
                "买入",
                "奥雷利安工业集团",
                "市价",
                "10 / 10",
                "市价",
                "已成交",
                "当日有效",
                copy("成交额 15.96K", "Filled 15.96K")
              },
              {
                "卖出",
                "远洋系统集团",
                "限价",
                "75 / 75",
                "68.40",
                "已成交",
                "GTC",
                copy("成交额 5.13K", "Filled 5.13K")
              },
              {
                "买入",
                "子午线金属集团",
                "限价",
                "18 / 18",
                "83.10",
                "已过期",
                "GTC",
                copy("未成交 1.50K", "Unfilled 1.50K")
              },
              {
                "卖出",
                "科尔文材料集团",
                "限价",
                "12 / 60",
                "94.00",
                "已撤销",
                "分批 1/5",
                copy("已成交 1.13K", "Filled 1.13K")
              },
              {
                "买入",
                "晶格材料集团",
                "限价",
                "20 / 60",
                "100.00",
                "已成交",
                "分批 2/3",
                copy("成交额 2.00K", "Filled 2.00K")
              },
              {
                "卖出",
                "圣化金属合作社",
                "止损",
                "15 / 15",
                "112.50",
                "已过期",
                "基础止损",
                copy("未成交 1.69K", "Unfilled 1.69K")
              }
            }
            : new String[][] {
              {
                "买入",
                "天工集团",
                "限价",
                "40 / 100",
                "91.20",
                "活动中",
                "分批 2/5",
                copy("冻结 3.65K · 费 1.82", "Frozen 3.65K · Fee 1.82")
              },
              {
                "卖出",
                "哈尔登民生集团",
                "止损",
                "25 / 25",
                "74.80",
                "待触发",
                "基础止损",
                copy("预计 1.87K · 费 0.93", "Est. 1.87K · Fee 0.93")
              },
              {
                "买入",
                "奥雷利安工业集团",
                "市价",
                "10 / 40",
                "市价",
                "活动中",
                "分批 1/4",
                copy("预占 6.38K", "Reserved 6.38K")
              },
              {
                "卖出",
                "远洋系统集团",
                "限价",
                "75 / 75",
                "68.40",
                "部分成交",
                "当日有效",
                copy("成交 5.13K", "Filled 5.13K")
              },
              {
                "买入",
                "子午线金属集团",
                "限价",
                "18 / 18",
                "83.10",
                "活动中",
                "GTC",
                copy("冻结 1.50K", "Frozen 1.50K")
              },
              {
                "卖出",
                "科尔文材料集团",
                "限价",
                "12 / 60",
                "94.00",
                "活动中",
                "分批 1/5",
                copy("成交 1.13K", "Filled 1.13K")
              },
              {
                "买入",
                "晶格材料集团",
                "限价",
                "20 / 60",
                "100.00",
                "活动中",
                "分批 2/3",
                copy("冻结 2.00K", "Frozen 2.00K")
              }
            };
    float top = y + 44f;
    float gap = 8f;
    float columnGap = 10f;
    float cardW = (width - 20f - columnGap) * 0.5f;
    float rowH = Math.max(86f, (height - 54f - gap * 3f) / 4f);
    Color[] companyColors = {
      PreviewRedesignPrimitivesV1.ACCENT,
      PreviewRedesignPrimitivesV1.PURPLE,
      PreviewRedesignPrimitivesV1.TEAL,
      new Color(0xff9a3412),
      new Color(0xff7c4d03),
      PreviewRedesignPrimitivesV1.INFO,
      PreviewRedesignPrimitivesV1.ACCENT,
      PreviewRedesignPrimitivesV1.TEAL
    };
    for (int slot = 0; slot < 8; slot++) {
      int column = slot % 2;
      int gridRow = slot / 2;
      float cardX = x + 10f + column * (cardW + columnGap);
      float cardY = top + gridRow * (rowH + gap);
      if (slot >= rows.length) {
        PreviewReadOnlyDataV1.paintPorthole(
            graphics, UiRect.hostBounds(cardX + 8f, cardY + 5f, cardW - 16f, rowH - 10f));
        continue;
      }
      drawOrderCard(
          graphics, cardX, cardY, cardW, rowH, rows[slot], companyColors[slot], slot == 0);
    }
    PreviewRedesignPrimitivesV1.scrollbar(
        graphics,
        x + width - 7f,
        y + 48f,
        3f,
        Math.max(44f, height - 60f),
        history ? 0.72 : 0.94,
        0.02);
    if (history) {
      return;
    }
    // 悬停浮层只属于第一张卡片；移走即消失。示范状态下浮在卡片列表右侧。
    float tooltipW = 260f;
    float tooltipX = x + width - tooltipW - 18f;
    float tooltipY = top + rowH + gap + 4f;
    PreviewRedesignPrimitivesV1.tooltip(
        graphics,
        tooltipX,
        tooltipY,
        tooltipW,
        "天工集团 · 限价买入",
        "40 / 100 股",
        "价格 91.20 · GTC · 自动分批",
        "冻结 3.65K cr · 预计费用 1.82",
        "今日上限 20 股 · 剩余 3 批");
  }

  private static void drawOrderCard(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      String[] row,
      Color companyColor,
      boolean hovered) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      PreviewRedesignPrimitivesV1.panelSoft(
          g,
          x,
          y,
          width,
          height,
          hovered
              ? PreviewRedesignPrimitivesV1.CARD_SELECTED
              : PreviewRedesignPrimitivesV1.CARD_SOFT,
          hovered ? new Color(0xaa1d4ed8, true) : PreviewRedesignPrimitivesV1.LINE_SOFT);
    } finally {
      g.dispose();
    }
    boolean buy = "买入".equals(row[0]);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        row[0],
        x + 12f,
        y + 12f,
        40f,
        22f,
        buy
            ? PreviewRedesignPrimitivesV1.positiveSoft()
            : PreviewRedesignPrimitivesV1.negativeSoft(),
        null,
        buy ? gain() : loss(),
        true);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        row[1],
        x + 64f,
        y + 28f,
        Math.max(120f, width * 0.40f),
        PreviewRedesignPrimitivesV1.font(13, true),
        companyColor);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        row[2],
        x + 12f,
        y + 42f,
        54f,
        22f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.MUTED,
        false);
    float progressX = x + 76f;
    float progressW = Math.max(110f, width * 0.32f);
    double filled = parseFilledRatio(row[3]);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        progressX,
        y + 68f,
        progressW,
        5f,
        filled,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        buy ? gain() : loss());
    PreviewRedesignPrimitivesV1.text(
        graphics,
        row[3],
        progressX,
        y + 58f,
        progressW,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        row[4],
        x + width - 14f,
        y + 58f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        row[5],
        x + width - 86f,
        y + 12f,
        74f,
        22f,
        row[5].contains("撤")
            ? PreviewRedesignPrimitivesV1.CHIP_GREY
            : row[5].contains("过期")
                ? PreviewRedesignPrimitivesV1.AMBER_SOFT
                : row[5].contains("成交")
                    ? PreviewRedesignPrimitivesV1.GREEN_SOFT
                    : row[5].contains("待")
                        ? PreviewRedesignPrimitivesV1.AMBER_SOFT
                        : PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        row[5].contains("撤")
            ? PreviewRedesignPrimitivesV1.MUTED
            : row[5].contains("过期")
                ? PreviewRedesignPrimitivesV1.AMBER
                : row[5].contains("成交")
                    ? PreviewRedesignPrimitivesV1.GREEN
                    : row[5].contains("待")
                        ? PreviewRedesignPrimitivesV1.AMBER
                        : PreviewRedesignPrimitivesV1.ACCENT,
        false);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        row[6],
        x + 12f,
        y + height - 11f,
        width * 0.46f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    if (row.length > 7) {
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          row[7],
          x + width - 12f,
          y + height - 11f,
          width * 0.48f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static double parseFilledRatio(String progress) {
    String[] parts = progress.split("/");
    if (parts.length != 2) {
      return 0d;
    }
    try {
      double filled = Double.parseDouble(parts[0].trim());
      double total = Double.parseDouble(parts[1].trim());
      return total <= 0d ? 0d : Math.max(0d, Math.min(1d, filled / total));
    } catch (NumberFormatException ignored) {
      return 0d;
    }
  }

  private static void drawExecutionRhythm(
      Graphics2D graphics, float x, float y, float width, float height) {
    float portholeW = Math.min(260f, width * 0.22f);
    float portholeH = height - 32f;
    boolean portholeVisible = portholeW >= 140f && portholeH >= 64f;
    float holeX = x + width - 16f - portholeW;
    float holeY = y + 16f;
    float contentW = portholeVisible ? Math.max(360f, holeX - x - 14f) : width;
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
        "分批执行",
        x + 16f,
        y + 27f,
        90f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "天工集团 · 剩余 60 / 100 股",
        x + 96f,
        y + 27f,
        Math.max(120f, contentW - 216f),
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "今日上限 20 股",
        x + contentW - 128f,
        y + 10f,
        112f,
        23f,
        PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
    String[] days = {"03-24", "03-25", "03-26", "03-27", "03-28"};
    String[] states = {"已成交 20", "已成交 20", "今日 20", "待执行 20", "待执行 20"};
    float innerX = x + 18f;
    float innerW = contentW - 36f;
    float step = innerW / days.length;
    float timelineY = y + 66f;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.drawLine(
          Math.round(innerX),
          Math.round(timelineY),
          Math.round(innerX + innerW),
          Math.round(timelineY));
    } finally {
      g.dispose();
    }
    for (int index = 0; index < days.length; index++) {
      float cx = innerX + step * index;
      Color color;
      if (index < 2) {
        color = PreviewRedesignPrimitivesV1.GREEN;
      } else if (index == 2) {
        color = PreviewRedesignPrimitivesV1.ACCENT;
      } else {
        color = new Color(0xffa7b0bd);
      }
      Graphics2D marker = (Graphics2D) graphics.create();
      try {
        marker.setColor(color);
        marker.fill(new RoundRectangle2D.Float(cx - 5f, timelineY - 5f, 10f, 10f, 10f, 10f));
      } finally {
        marker.dispose();
      }
      PreviewRedesignPrimitivesV1.text(
          graphics,
          days[index],
          cx + 8f,
          y + 58f,
          step - 10f,
          PreviewRedesignPrimitivesV1.font(11, index == 2),
          index == 2 ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          states[index],
          cx + 8f,
          y + 80f,
          step - 10f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    }
    float barY = y + height - 22f;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 16f,
        barY,
        contentW - 32f,
        6f,
        0.4,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "已执行 40%",
        x + 16f,
        barY - 6f,
        120f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    if (portholeVisible) {
      PreviewReadOnlyDataV1.paintPorthole(
          graphics, UiRect.hostBounds(holeX, holeY, portholeW, portholeH));
    }
  }

  private static void drawSelectedOrderDetails(
      Graphics2D graphics, float x, float y, float width, float height) {
    boolean history = Boolean.getBoolean("sxb.preview.ordersHistory");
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
        "委托详情",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        history ? "已成交" : "活动中",
        x + width - 70f,
        y + 10f,
        56f,
        22f,
        history ? PreviewRedesignPrimitivesV1.GREEN_SOFT : PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        history ? PreviewRedesignPrimitivesV1.GREEN : PreviewRedesignPrimitivesV1.ACCENT,
        false);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "天工集团",
        x + 14f,
        y + 54f,
        150f,
        PreviewRedesignPrimitivesV1.font(18, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    float sideChipX = x + (PreviewCopyV1.english() ? 168f : 112f);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "买入",
        sideChipX,
        y + 37f,
        42f,
        21f,
        PreviewRedesignPrimitivesV1.positiveSoft(),
        null,
        gain(),
        true);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "限价",
        sideChipX + 48f,
        y + 37f,
        42f,
        21f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.MUTED,
        false);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        history ? "40 / 40 已成交" : "40 / 100 已成交",
        x + 14f,
        y + 82f,
        width - 28f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        history ? "0 剩余" : "60 剩余",
        x + width - 14f,
        y + 82f,
        80f,
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 14f,
        y + 90f,
        width - 28f,
        8f,
        history ? 1.0 : 0.4,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        gain());
    drawInspectorKeyValue(graphics, x + 14f, y + 117f, (width - 36f) * 0.5f, "限价", "91.20");
    drawInspectorKeyValue(
        graphics, x + 22f + (width - 36f) * 0.5f, y + 117f, (width - 36f) * 0.5f, "有效期", "GTC");
    drawInspectorKeyValue(graphics, x + 14f, y + 145f, (width - 36f) * 0.5f, "冻结", "3.65K");
    drawInspectorKeyValue(
        graphics, x + 22f + (width - 36f) * 0.5f, y + 145f, (width - 36f) * 0.5f, "预计费用", "1.82");
    drawInspectorKeyValue(graphics, x + 14f, y + 173f, (width - 36f) * 0.5f, "今日上限", "20 股");
    drawInspectorKeyValue(
        graphics, x + 22f + (width - 36f) * 0.5f, y + 173f, (width - 36f) * 0.5f, "剩余批次", "3 批");
  }

  private static void drawOrderPriceChart(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_LAVENDER,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "价格路径",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "限价 91.20",
        x + width - 92f,
        y + 9f,
        78f,
        22f,
        PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
    float plotX = x + 14f;
    float plotY = y + 42f;
    float plotW = width - 28f;
    float plotH = height - 86f;
    for (int index = 0; index < 4; index++) {
      float gridY = plotY + plotH * index / 3f;
      PreviewRedesignPrimitivesV1.hairline(
          graphics, plotX, gridY, plotX + plotW, gridY, PreviewRedesignPrimitivesV1.LINE_SOFT);
    }
    double[] points = {84.8, 85.6, 86.1, 87.2, 86.6, 88.4, 88.0, 89.6, 88.9, 89.8, 89.2, 89.6};
    double minimum = 84d;
    double maximum = 92d;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      Path2D.Float line = new Path2D.Float();
      for (int index = 0; index < points.length; index++) {
        float px = plotX + plotW * index / (points.length - 1f);
        float py =
            plotY + plotH - (float) ((points[index] - minimum) / (maximum - minimum)) * plotH;
        if (index == 0) {
          line.moveTo(px, py);
        } else {
          line.lineTo(px, py);
        }
      }
      g.setColor(PreviewRedesignPrimitivesV1.ACCENT);
      g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.draw(line);
      float limitY = plotY + plotH - (float) ((91.2d - minimum) / (maximum - minimum)) * plotH;
      g.setColor(new Color(0xaa1d4ed8));
      g.setStroke(
          new BasicStroke(
              1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {5f, 4f}, 0f));
      g.drawLine(
          Math.round(plotX), Math.round(limitY), Math.round(plotX + plotW), Math.round(limitY));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "89.60",
        x + 14f,
        y + height - 14f,
        80f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "现价",
        x + 54f,
        y + height - 14f,
        60f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "距限价 -1.60",
        x + width - 14f,
        y + height - 14f,
        110f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
  }

  private static void drawExecutionConstraints(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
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
        history ? copy("成交结果", "Execution Result") : copy("执行约束", "Execution Constraints"),
        x + 14f,
        y + 25f,
        width - 28f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    if (history) {
      drawInspectorKeyValue(
          graphics, x + 14f, y + 50f, width - 28f, copy("成交数量", "Filled Qty"), "40 sh");
      drawInspectorKeyValue(
          graphics, x + 14f, y + 78f, width - 28f, copy("成交均价", "Average Price"), "91.20");
      drawInspectorKeyValue(
          graphics, x + 14f, y + 106f, width - 28f, copy("成交金额", "Notional"), "3.65K cr");
      drawInspectorKeyValue(
          graphics, x + 14f, y + 134f, width - 28f, copy("预计费用", "Est. Fee"), "1.82 cr");
      drawInspectorKeyValue(
          graphics,
          x + 14f,
          y + 162f,
          width - 28f,
          copy("终态", "Final Status"),
          copy("已成交", "Filled"));
    } else {
      Graphics2D linked = (Graphics2D) graphics.create();
      try {
        linked.setColor(new Color(0x181d4ed8, true));
        linked.fill(new RoundRectangle2D.Float(x + 8f, y + 122f, width - 16f, 31f, 10f, 10f));
        linked.setColor(new Color(0x441d4ed8, true));
        linked.setStroke(new BasicStroke(1f));
        linked.draw(new RoundRectangle2D.Float(x + 8.5f, y + 122.5f, width - 17f, 30f, 10f, 10f));
      } finally {
        linked.dispose();
      }
      drawInspectorKeyValue(graphics, x + 14f, y + 50f, width - 28f, "可用保证金", "124.00K cr");
      drawInspectorKeyValue(graphics, x + 14f, y + 78f, width - 28f, "今日剩余额度", "20 股");
      drawInspectorKeyValue(graphics, x + 14f, y + 106f, width - 28f, "风险检查", "通过");
      drawInspectorKeyValue(graphics, x + 14f, y + 134f, width - 28f, "冻结资金", "3.65K cr");
      drawInspectorKeyValue(graphics, x + 14f, y + 162f, width - 28f, "预计费用", "1.82 cr");
    }
  }

  private static void drawSliceHistory(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_ROSE,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "切片记录",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    String[][] rows =
        history
            ? new String[][] {
              {"03-25", "20 股", "91.18", "已成交"},
              {"03-24", "20 股", "91.20", "已成交"}
            }
            : new String[][] {
              {"03-25", "20 股", "91.18", "已成交"},
              {"03-24", "20 股", "91.20", "已成交"},
              {"03-26", "20 股", "91.20", "待执行"},
              {"03-27", "20 股", "91.20", "待执行"}
            };
    float rowStep = Math.max(28f, Math.min(36f, (height - 42f) / rows.length));
    for (int index = 0; index < rows.length; index++) {
      float rowY = y + 40f + index * rowStep;
      PreviewRedesignPrimitivesV1.hairline(
          graphics, x + 12f, rowY, x + width - 12f, rowY, PreviewRedesignPrimitivesV1.LINE_SOFT);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[index][0],
          x + 14f,
          rowY + 20f,
          64f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[index][1],
          x + 90f,
          rowY + 20f,
          62f,
          PreviewRedesignPrimitivesV1.font(11, true),
          PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          rows[index][2],
          x + width - 74f,
          rowY + 20f,
          64f,
          PreviewRedesignPrimitivesV1.font(11, true),
          PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          rows[index][3],
          x + width - 12f,
          rowY + 20f,
          58f,
          PreviewRedesignPrimitivesV1.font(11, false),
          rows[index][3].contains("待")
              ? PreviewRedesignPrimitivesV1.AMBER
              : PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static void drawOrderActions(
      Graphics2D graphics, float x, float y, float width, float height, boolean history) {
    float gap = 8f;
    float half = (width - gap) * 0.5f;
    drawButton(
        graphics,
        history ? "只读" : "撤单",
        x,
        y,
        half,
        height,
        history ? PreviewRedesignPrimitivesV1.CARD_SOFT : PreviewRedesignPrimitivesV1.RED_SOFT,
        history ? PreviewRedesignPrimitivesV1.MUTED : PreviewRedesignPrimitivesV1.RED);
    drawButton(
        graphics,
        "查看公司",
        x + half + gap,
        y,
        half,
        height,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
  }

  private static void drawInspectorKeyValue(
      Graphics2D graphics, float x, float y, float width, String label, String value) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 12f,
        width * 0.55f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 14f,
        width * 0.45f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x, y + 21f, x + width, y + 21f, PreviewRedesignPrimitivesV1.LINE_SOFT);
  }

  private static String copy(String zhHans, String enUs) {
    return PreviewCopyV1.english() ? enUs : zhHans;
  }

  private static void drawButton(
      Graphics2D graphics,
      String label,
      float x,
      float y,
      float width,
      float height,
      Color fill,
      Color textColor) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(fill);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(
          fill.equals(PreviewRedesignPrimitivesV1.CARD_SOFT)
              ? PreviewRedesignPrimitivesV1.LINE
              : new Color(textColor.getRed(), textColor.getGreen(), textColor.getBlue(), 120));
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      PreviewRedesignPrimitivesV1.textBox(
          g,
          label,
          x + 6f,
          y,
          width - 12f,
          height,
          PreviewRedesignPrimitivesV1.font(12, true),
          textColor,
          1);
    } finally {
      g.dispose();
    }
  }
}
