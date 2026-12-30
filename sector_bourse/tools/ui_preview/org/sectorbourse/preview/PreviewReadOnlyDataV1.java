/*
 * 职责：为 Java2D 示意生成订单、账户、诊断、失效检查器和活动托盘的共享只读内容规格并绘制 retained 视图。
 * 输入/输出：视口、示意状态和 Workspace 输出像素；不读取游戏、存档、运行时或正式数据。
 * 不变量：所有示意页面使用 ReadOnlyDataViewV1、UiRoot、滚动和表格，不维护第二套布局或命中。
 * 边界：只用于 LAYOUT SCHEMATIC 预检，不证明真实字体、GL 裁剪、输入或业务路径。
 * 失败语义：非法视口尺寸由共享视图拒绝，调用方不得吞掉异常生成伪通过图片。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.preview;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 只读交易页面的 Java2D 示意内容与绘制入口。 */
final class PreviewReadOnlyDataV1 {
  private PreviewReadOnlyDataV1() {}

  static void draw(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      ReadOnlyDataContentV1 content) {
    draw(graphics, x, y, width, height, content, false, 0L);
  }

  static void draw(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      ReadOnlyDataContentV1 content,
      boolean allowPorthole) {
    draw(graphics, x, y, width, height, content, allowPorthole, 0L);
  }

  static void draw(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      ReadOnlyDataContentV1 content,
      boolean allowPorthole,
      long animationTimeNanos) {
    draw(graphics, x, y, width, height, content, allowPorthole, "", animationTimeNanos);
  }

  /**
   * 使用生产 retained 只读视图绘制一个页面区域。
   *
   * <p>chainSurfaceHint 只用于没有动作可推断数据链表面的观景台页面；正常订单和账户页传空串， 继续由 ReadOnlyDataViewV1
   * 根据页签、工具栏和表格自动推断，避免预览旁路生产绑定逻辑。
   */
  static void draw(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      ReadOnlyDataContentV1 content,
      boolean allowPorthole,
      String chainSurfaceHint,
      long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    ReadOnlyDataViewV1 view =
        new ReadOnlyDataViewV1(viewWidth, viewHeight, content, allowPorthole, chainSurfaceHint);
    UiRoot root = new UiRoot(view);
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(x), Math.round(y));
      viewGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, animationTimeNanos);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      if ("bottom".equalsIgnoreCase(System.getProperty("sxb.preview.scroll", "").trim())) {
        // 账户活动正文位于持仓和风险摘要之后。静态截图需要展示用户滚动到底后的真实视口；
        // 这里只移动同一个 retained ScrollView，不复制一套“日历页”或伪造第二布局。
        view.scrollView().scrollTo(Integer.MAX_VALUE);
      }
      root.paint(context);
      if (allowPorthole) {
        // 舷窗开口不是第二套业务页面：它直接清除 retained 视图测量出的剩余区域，
        // 因此内容长短变化时，预览和运行时都会得到同一几何并同步收放。
        paintPorthole(viewGraphics, view.portholeBounds(), animationTimeNanos);
      }
    } finally {
      viewGraphics.dispose();
    }
  }

  /**
   * 在已绘制完成的 retained 页面上开出真实透明舷窗：清除开口像素并画浅灰金属窗框、密封圈、 内侧细高光与四角铆钉。几何完全来自 {@link
   * ReadOnlyDataViewV1#portholeBounds()}。
   */
  static void paintPorthole(Graphics2D graphics, UiRect hole) {
    paintPorthole(graphics, hole, 0L);
  }

  /** 在透明开口上叠加低透明度蓝绿冷调玻璃与缓慢呼吸的白色高光。玻璃层保持 5%–15% 白色占比， 不做模糊， 底层 Campaign 星图始终清晰可见。 */
  static void paintPorthole(Graphics2D graphics, UiRect hole, long animationTimeNanos) {
    if (graphics == null || hole == null || !hole.isPositive()) {
      return;
    }
    float radius = TradingWorkstationPortholeV1.openingRadius(hole.width(), hole.height());
    float band = TradingWorkstationPortholeV1.FRAME_BAND;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float outerRadius = radius + band;
      RoundRectangle2D.Float ring =
          new RoundRectangle2D.Float(
              hole.x() - band,
              hole.y() - band,
              hole.width() + band * 2f,
              hole.height() + band * 2f,
              outerRadius * 2f,
              outerRadius * 2f);
      RoundRectangle2D.Float opening =
          new RoundRectangle2D.Float(
              hole.x(), hole.y(), hole.width(), hole.height(), radius * 2f, radius * 2f);
      // 先画大圆角金属环，再把大圆角开口重新清成透明：环沿圆角弯曲且开口内不保留任何像素。
      g.setPaint(
          new GradientPaint(
              0f,
              hole.y() - band,
              new Color(0xffd7dde5),
              0f,
              hole.bottom() + band,
              new Color(0xffaeb7c2)));
      g.fill(ring);
      g.setComposite(AlphaComposite.Clear);
      g.fill(opening);
      g.setComposite(AlphaComposite.SrcOver);
      g.setPaint(null);
      float whiteAlpha = TradingWorkstationPortholeV1.glassWhiteAlpha(animationTimeNanos);
      float sheenAlpha = TradingWorkstationPortholeV1.glassSheenAlpha(animationTimeNanos);
      float tintAlpha = TradingWorkstationPortholeV1.glassTintAlpha(animationTimeNanos);
      float rimAlpha = TradingWorkstationPortholeV1.glassRimAlpha(animationTimeNanos);
      // 极薄蓝绿染色先压底，再叠 5%–15% 均匀白色呼吸层，避免透明 PNG 上的渐变量化横带。
      g.setColor(glassColor(TradingWorkstationPortholeV1.GLASS_TINT_RGB, tintAlpha));
      g.fill(opening);
      g.setColor(new Color(255, 255, 255, toAlphaByte(whiteAlpha + sheenAlpha)));
      g.fill(opening);
      g.setPaint(null);
      float glassInset = 4f;
      g.setColor(new Color(226, 250, 253, toAlphaByte(rimAlpha)));
      g.setStroke(new BasicStroke(1.3f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() + glassInset,
              hole.y() + glassInset,
              Math.max(1f, hole.width() - glassInset * 2f),
              Math.max(1f, hole.height() - glassInset * 2f),
              Math.max(1f, radius - glassInset) * 2f,
              Math.max(1f, radius - glassInset) * 2f));
      // 外沿倒角、深色密封圈与内侧细高光均跟随大圆角开口。
      float outer = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET;
      g.setColor(new Color(0xff6b7280));
      g.setStroke(new BasicStroke(1f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - outer,
              hole.y() - outer,
              hole.width() + outer * 2f,
              hole.height() + outer * 2f,
              (radius + outer) * 2f,
              (radius + outer) * 2f));
      g.setColor(new Color(0xff3f4a57));
      g.setStroke(new BasicStroke(1.8f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - 0.4f,
              hole.y() - 0.4f,
              hole.width() + 0.8f,
              hole.height() + 0.8f,
              radius * 2f,
              radius * 2f));
      float inset = TradingWorkstationPortholeV1.FRAME_HIGHLIGHT_INSET;
      g.setColor(new Color(255, 255, 255, 150));
      g.setStroke(new BasicStroke(1f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() + inset,
              hole.y() + inset,
              Math.max(1f, hole.width() - inset * 2f),
              Math.max(1f, hole.height() - inset * 2f),
              Math.max(1f, radius - inset) * 2f,
              Math.max(1f, radius - inset) * 2f));
      // 四角小铆钉落在圆角金属环的圆弧中点。
      float diag = (radius + band * 0.5f) * 0.70710678f;
      float[][] centers = {
        {hole.x() + radius - diag, hole.y() + radius - diag},
        {hole.right() - radius + diag, hole.y() + radius - diag},
        {hole.x() + radius - diag, hole.bottom() - radius + diag},
        {hole.right() - radius + diag, hole.bottom() - radius + diag}
      };
      for (float[] center : centers) {
        g.setColor(new Color(0xff7b8794));
        g.fill(new Ellipse2D.Float(center[0] - 2.2f, center[1] - 2.2f, 4.4f, 4.4f));
        g.setColor(new Color(0xffe8ecf1));
        g.fill(new Ellipse2D.Float(center[0] - 1.4f, center[1] - 1.4f, 2.8f, 2.8f));
      }
    } finally {
      g.dispose();
    }
  }

  private static Color glassColor(int rgb, float alpha) {
    return new Color((rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff, toAlphaByte(alpha));
  }

  private static int toAlphaByte(float alpha) {
    return Math.max(0, Math.min(255, Math.round(alpha * 255f)));
  }

  static void drawStaleInspector(Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket) {
    draw(
        graphics, ticket.x(), ticket.y(), ticket.width(), ticket.height(), staleInspectorContent());
  }

  static ReadOnlyDataContentV1 ordersContent(boolean history) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    List<ReadOnlyDataContentV1.ActionV1> toolbar = new ArrayList<>();
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            history ? "订单历史" : "活动委托"));
    toolbar.add(action("order-view", history ? "视图：历史 >" : "视图：活动 >", true, history));
    if (!history) {
      toolbar.add(action("order-filter", "状态：全部  >", true, false));
    }
    String[][] source =
        history
            ? new String[][] {
              {"买入", "限价", "科尔文材料集团", "100/100", "91.20", "已完成"},
              {"卖出", "止损", "哈尔登民生集团", "25/25", "74.80", "已撤销"},
              {"买入", "市价", "奥雷利安工业集团", "40/40", "市价", "已完成"},
              {"卖出", "限价", "远洋系统集团", "75/75", "68.40", "已完成"},
              {"买入", "限价", "子午线金属集团", "18/18", "83.10", "已过期"},
              {"卖出", "限价", "科尔文材料集团", "60/60", "94.00", "已完成"},
              {"买入", "止损", "轨道工厂制造公司", "20/20", "102.50", "已拒绝"}
            }
            : new String[][] {
              {"买入", "限价", "科尔文材料集团", "40/100", "91.20", "活动中"},
              {"卖出", "止损", "哈尔登民生集团", "25/25", "74.80", "等待触发"},
              {"买入", "市价", "奥雷利安工业集团", "10/40", "市价", "活动中"},
              {"卖出", "限价", "远洋系统集团", "75/75", "68.40", "活动中"},
              {"买入", "限价", "子午线金属集团", "18/18", "83.10", "活动中"},
              {"卖出", "限价", "科尔文材料集团", "12/60", "94.00", "活动中"},
              {"买入", "止损", "轨道工厂制造公司", "20/20", "102.50", "等待触发"}
            };
    List<ReadOnlyDataContentV1.RowV1> rows = new ArrayList<>();
    for (int index = 0; index < source.length; index++) {
      String[] row = source[index];
      boolean terminal =
          row[5].equals("已完成")
              || row[5].equals("已撤销")
              || row[5].equals("已过期")
              || row[5].equals("已拒绝");
      ReadOnlyDataContentV1.ToneV1 tone =
          terminal
              ? ReadOnlyDataContentV1.ToneV1.MUTED
              : row[0].equals("卖出")
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE;
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              "preview-order-" + index,
              translated(row),
              tone,
              2,
              PreviewCopyV1.t(row[2]),
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .argb()));
    }
    blocks.add(
        table(
            "",
            Arrays.asList(
                column("方向", 0.08f, 52, UiTextAlignment.LEFT),
                column("类型", 0.12f, 66, UiTextAlignment.LEFT),
                column("公司", 0.34f, 180, UiTextAlignment.LEFT),
                column("数量", 0.13f, 80, UiTextAlignment.RIGHT),
                column("价格", 0.13f, 80, UiTextAlignment.RIGHT),
                column("状态", 0.20f, 110, UiTextAlignment.LEFT)),
            rows,
            "preview-order-0",
            (selected, index) -> noOp()));
    if (history) {
      blocks.add(
          text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              "终态委托只读，不产生新的撤单或预占。"));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(), 0, null, toolbar, blocks, null);
  }

  static ReadOnlyDataContentV1 accountContent() {
    return accountContent(AccountActivityModeV1.LEDGER);
  }

  /**
   * 构造与运行时同一信息层级的账户页样本。
   *
   * <p>顶部持仓与风险摘要始终属于账户总览，活动区由生产枚举选择账本、交易日历、成交或风险事件。 预览不另画第二套账户卡片，只把确定性样本交给 ReadOnlyDataViewV1
   * 的固定页签、滚动区和表格。
   */
  static ReadOnlyDataContentV1 accountContent(AccountActivityModeV1 mode) {
    if (mode == null) {
      throw new IllegalArgumentException("account activity mode must not be null");
    }
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "持仓"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            "浮动盈亏  +15.75K cr  (+3.93%)"));
    blocks.add(table("", positionColumns(), positionRows(), "", null));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险与保证金"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "健康   保证金比例 184.2%   保证金权益 1.24M cr   可用保证金 612.40K cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "总敞口 21.80K cr   净敞口 8.20K cr   初始保证金 4.80K cr   维持保证金 2.70K cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "融资借款 0.0000 cr   无担保债务 0.0000 cr   已确认应付 0.0000 cr   " + "风险缓冲 967.40K cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "召回 0   强制买券 0   活动风险订单 1   熔断状态 0"));
    List<ReadOnlyDataContentV1.ActionV1> toolbar =
        mode == AccountActivityModeV1.CALENDAR
            ? Arrays.asList(
                action("account-calendar-previous", "<", true, false),
                action("account-calendar-next", ">", true, false))
            : Collections.<ReadOnlyDataContentV1.ActionV1>emptyList();
    ReadOnlyDataContentV1.PagerV1 pager = null;
    switch (mode) {
      case LEDGER:
        blocks.addAll(accountLedgerBlocks());
        pager = accountPager();
        break;
      case CALENDAR:
        blocks.addAll(accountCalendarBlocks());
        break;
      case FILLS:
        blocks.add(accountFillsTable());
        pager = accountPager();
        break;
      case RISK:
        blocks.addAll(accountRiskEventBlocks());
        pager = accountPager();
        break;
      default:
        throw new IllegalArgumentException("unsupported account activity mode: " + mode.id());
    }
    // 页签固定由运行时枚举派生；日历必须是活动区的一种模式，不能再挤进侧栏形成双入口。
    List<String> tabs = translated(Arrays.asList("账本流水", "交易日历", "成交", "风险事件"));
    return new ReadOnlyDataContentV1(tabs, mode.index(), index -> noOp(), toolbar, blocks, pager);
  }

  private static List<ReadOnlyDataContentV1.BlockV1> accountLedgerBlocks() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        ReadOnlyDataContentV1.highlightedText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            PreviewCopyV1.t(
                "成交结算  206-01-10  市场点 9  可用现金 +3.65K cr  已实现盈亏 +36.0000 cr  科尔文材料集团 x40"),
            PreviewCopyV1.t("科尔文材料集团"),
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "借券费  206-01-09  市场点 8  可用现金 -1.2000 cr  费用 +1.2000 cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "融资利息  206-01-08  市场点 7  可用现金 -18.4000 cr  费用 +18.4000 cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "月度股息  206-01-05  市场点 4  可用现金 +24.0000 cr  股息 +24.0000 cr"));
    return blocks;
  }

  private static ReadOnlyDataContentV1.TableV1 accountFillsTable() {
    List<ReadOnlyDataContentV1.ColumnV1> columns =
        Arrays.asList(
            column("方向", 0.10f, 52, UiTextAlignment.LEFT),
            column("公司", 0.32f, 130, UiTextAlignment.LEFT),
            column("数量", 0.12f, 56, UiTextAlignment.RIGHT),
            column("价格", 0.14f, 64, UiTextAlignment.RIGHT),
            column("费用", 0.14f, 64, UiTextAlignment.RIGHT),
            column("盈亏", 0.18f, 80, UiTextAlignment.RIGHT));
    String[][] fills = {
      {"买入", "科尔文材料集团", "40", "1360.00", "1.36", "-"},
      {"卖出", "哈尔登民生集团", "25", "1122.00", "0.84", "+1.28K cr"},
      {"买入", "远洋系统集团", "30", "1026.00", "0.92", "-"},
      {"卖出", "奥雷利安工业集团", "10", "1596.00", "0.48", "+420.00 cr"}
    };
    List<ReadOnlyDataContentV1.RowV1> rows = new ArrayList<>();
    for (int index = 0; index < fills.length; index++) {
      String[] row = fills[index];
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              "preview-fill-" + index,
              translated(row),
              "卖出".equals(row[0])
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE,
              1,
              PreviewCopyV1.t(row[1]),
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .argb()));
    }
    return table("", columns, rows, "preview-fill-1", (selected, index) -> noOp());
  }

  private static List<ReadOnlyDataContentV1.BlockV1> accountRiskEventBlocks() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "市场  206-03-14  市场点 240  警告  风险预警"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "订单  206-03-13  市场点 239  信息  活动中"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场  206-03-12  市场点 238  信息  已暂停 · 暂停交易  深锚资源系统"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险  206-03-11  市场点 237  信息  无风险敞口"));
    return blocks;
  }

  private static List<ReadOnlyDataContentV1.BlockV1> accountCalendarBlocks() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "206 年 3 月"));
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            "",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("净额"), "+2.28K", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("已实现"), "+2.40K", ReadOnlyDataContentV1.ToneV1.POSITIVE),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("股息"), "+0", ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("费用"), "120", ReadOnlyDataContentV1.ToneV1.WARNING))));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            "206-03-14  已实现 +2.4K  股息 +0  费用 -120  净额 +2.28K  事件 3"));
    List<ReadOnlyDataContentV1.CalendarDayV1> days = new ArrayList<>(30);
    for (int day = 1; day <= 30; day++) {
      boolean observed = day <= 26 && day % 4 != 0;
      String amount = day % 5 == 0 ? "-820" : day % 3 == 0 ? "0" : "+1.2K";
      String label =
          observed
              ? String.format(Locale.ROOT, "%02d\n%s", day, amount)
              : String.format(Locale.ROOT, "%02d\n--", day);
      ReadOnlyDataContentV1.ToneV1 tone =
          !observed
              ? ReadOnlyDataContentV1.ToneV1.MUTED
              : day % 5 == 0
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : day % 3 == 0
                      ? ReadOnlyDataContentV1.ToneV1.TEXT
                      : ReadOnlyDataContentV1.ToneV1.POSITIVE;
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day, label, tone, day <= 26, day == 14, () -> noOp()));
    }
    blocks.add(ReadOnlyDataContentV1.calendar("", days));
    return blocks;
  }

  private static ReadOnlyDataContentV1.PagerV1 accountPager() {
    return new ReadOnlyDataContentV1.PagerV1(
        PreviewCopyV1.t("页 1/2"), "<", ">", false, true, () -> noOp(), () -> noOp());
  }

  /** 构造独立观景台页面的指标条；正文剩余空间由共享视图测量后开成透明舷窗。 */
  static ReadOnlyDataContentV1 portholeContent() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        ReadOnlyDataContentV1.metrics(
            "",
            Arrays.asList(
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("净资产"), "1.24M cr", ReadOnlyDataContentV1.ToneV1.FOCUS),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("现金余额"), "824.20K cr", ReadOnlyDataContentV1.ToneV1.INFO),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("持仓"), "4", ReadOnlyDataContentV1.ToneV1.TEXT),
                new ReadOnlyDataContentV1.MetricV1(
                    PreviewCopyV1.t("风险"),
                    PreviewCopyV1.t("健康"),
                    ReadOnlyDataContentV1.ToneV1.SUCCESS))));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "当前星区 · 实时实景"));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  static ReadOnlyDataContentV1 diagnosticsContent() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "运行状态"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "会话编号 00000041   日 240  市场时点 0   数据 已提交"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "最近读取失败 系统正常"));
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "持久化"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "状态 ACTIVE  允许写入 可写  映射身份 映射稳定"));
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "市场健康"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "上市 51   停牌 27   退市 4   结算 0   其他 0"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "持仓批次 4   活动委托 7"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险与订单事件"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "当前风险 健康"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "市场点 240   风险   警告   风险预警"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "市场点 240   订单   信息   活动中"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场点 240   市场   信息   已暂停 · 暂停交易   深锚资源系统"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场点 240   风险   信息   无风险敞口"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "NPC 归因诊断"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "上下文  日期 206-03-14  活动 3  已显示 3"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "模型时点  散户 +0.12%  机构 -0.04%  势力 +0.08%  来源 3  压力 0.02%"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            "驱动  市场恢复  深锚站 / 食品  206-03-13  来源压力 +0.02%  原值 +0.02%  权重 1x"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.NEGATIVE,
            "驱动  市场压力  风蚀中枢 / 燃料  206-03-13  来源压力 -0.014%  原值 -0.014%  权重 1x"));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static ReadOnlyDataContentV1 staleInspectorContent() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<>();
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "数据暂不可用 / 已暂停交易"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "实时数据暂不可用，交易已暂停。"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            PreviewCopyV1.t(PreviewCatalogSampleV1.DEFAULT_COMPANY),
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "参考价 1367.70  买价 1367.10  卖价 1368.30"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "账户  现金余额 824.20K cr  订单预占 126.40K cr"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "持仓价值 136.77K cr  持仓批次 2  活动订单 2"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "持仓  100  持仓均价 1326.00"));
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "活动订单"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "活动中  限价 买入 40"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "等待触发  止损 卖出 25"));
    blocks.add(
        text(ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "最近成交"));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "买入 20 @ 1353.00"));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static ReadOnlyDataContentV1 singleText(String value, ReadOnlyDataContentV1.ToneV1 tone) {
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        Collections.<ReadOnlyDataContentV1.BlockV1>singletonList(
            text(ReadOnlyDataContentV1.TextRoleV1.BODY, tone, value)),
        null);
  }

  private static List<ReadOnlyDataContentV1.ColumnV1> positionColumns() {
    return Arrays.asList(
        column("公司", 0.22f, 120, UiTextAlignment.LEFT),
        column("数量", 0.10f, 54, UiTextAlignment.RIGHT),
        column("开仓价", 0.12f, 70, UiTextAlignment.RIGHT),
        column("最新价", 0.12f, 70, UiTextAlignment.RIGHT),
        column("市值", 0.18f, 100, UiTextAlignment.RIGHT),
        column("盈亏", 0.26f, 130, UiTextAlignment.RIGHT));
  }

  private static List<ReadOnlyDataContentV1.RowV1> positionRows() {
    String[][] positions = {
      {"科尔文材料集团", "100", "1326.00", "1367.70", "136.77K cr", "+4.17K cr"},
      {"哈尔登民生集团", "80", "1081.50", "1122.00", "89.76K cr", "+3.24K cr"},
      {"奥雷利安工业集团", "-40", "1638.00", "1596.00", "-63.84K cr", "+1.68K cr"},
      {"远洋系统集团", "120", "970.50", "1026.00", "123.12K cr", "+6.66K cr"}
    };
    List<ReadOnlyDataContentV1.RowV1> rows = new ArrayList<>();
    for (int index = 0; index < positions.length; index++) {
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              "preview-position-" + index,
              translated(positions[index]),
              positions[index][1].startsWith("-")
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE,
              0,
              PreviewCopyV1.t(positions[index][0]),
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .argb()));
    }
    return rows;
  }

  private static ReadOnlyDataContentV1.TextV1 text(
      ReadOnlyDataContentV1.TextRoleV1 role, ReadOnlyDataContentV1.ToneV1 tone, String value) {
    return ReadOnlyDataContentV1.text(role, tone, PreviewCopyV1.t(value));
  }

  private static ReadOnlyDataContentV1.ActionV1 action(
      String id, String label, boolean enabled, boolean selected) {
    return new ReadOnlyDataContentV1.ActionV1(
        id, PreviewCopyV1.t(label), enabled, selected, PreviewReadOnlyDataV1::noOp);
  }

  private static ReadOnlyDataContentV1.ColumnV1 column(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new ReadOnlyDataContentV1.ColumnV1(
        PreviewCopyV1.t(header), weight, minimumWidth, alignment);
  }

  private static ReadOnlyDataContentV1.TableV1 table(
      String title,
      List<ReadOnlyDataContentV1.ColumnV1> columns,
      List<ReadOnlyDataContentV1.RowV1> rows,
      String selectedRowId,
      Table.SelectionListener listener) {
    return ReadOnlyDataContentV1.table(
        PreviewCopyV1.t(title), columns, rows, selectedRowId, listener);
  }

  private static List<String> translated(String[] values) {
    List<String> result = new ArrayList<>(values.length);
    for (String value : values) {
      result.add(PreviewCopyV1.t(value));
    }
    return result;
  }

  private static List<String> translated(List<String> values) {
    List<String> result = new ArrayList<>(values.size());
    for (String value : values) {
      result.add(PreviewCopyV1.t(value));
    }
    return result;
  }

  private static void noOp() {
    return;
  }
}
