/*
 * 职责：为 Java2D 示意生成订单、账户、诊断、失效检查器和活动托盘的共享只读内容规格并绘制 retained 视图。
 * 输入/输出：视口、示意状态和 Workspace 输出像素；不读取游戏、存档、运行时或正式数据。
 * 不变量：所有示意页面使用 ReadOnlyDataViewV1、UiRoot、滚动和表格，不维护第二套布局或命中。
 * 边界：只用于 LAYOUT SCHEMATIC 预检，不证明真实字体、GL 裁剪、输入或业务路径。
 * 失败语义：非法视口尺寸由共享视图拒绝，调用方不得吞掉异常生成伪通过图片。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountDashboardViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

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
    PreviewPortholeEnvironmentV1.paintPassThrough(graphics, hole, 0L);
  }

  /** 在透明开口上叠加极薄冷调底色、贴边折光与移动椭圆反光；中心不铺白膜，底层星图始终清晰可见。 */
  static void paintPorthole(Graphics2D graphics, UiRect hole, long animationTimeNanos) {
    PreviewPortholeEnvironmentV1.paintPassThrough(graphics, hole, animationTimeNanos);
  }

  static void drawStaleInspector(Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket) {
    draw(
        graphics, ticket.x(), ticket.y(), ticket.width(), ticket.height(), staleInspectorContent());
  }

  /** 使用生产账户仪表盘 retained 视图绘制预览，不维护第二套账户布局。 */
  static void drawAccountDashboard(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      AccountActivityModeV1 mode,
      long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    AccountDashboardViewV1 view =
        new AccountDashboardViewV1(viewWidth, viewHeight, AccountFixtureContentV1.dashboard(mode));
    UiRoot root = new UiRoot(view);
    for (org.sectorbourse.adapters.starsector.ui.framework.UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(x), Math.round(y));
      clipped.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      UiRect viewport = UiRect.viewport(viewWidth, viewHeight);
      root.layout(viewport, context);
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  /** 使用生产全屏日历 retained 视图绘制月历/年历与金额/百分比状态。 */
  static void drawAccountCalendar(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      boolean year,
      boolean percent,
      long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    AccountCalendarViewV1 view =
        new AccountCalendarViewV1(
            viewWidth, viewHeight, AccountFixtureContentV1.calendar(year, percent));
    drawRetainedView(
        graphics, x, y, viewWidth, viewHeight, view, view.focusTargets(), animationTimeNanos);
  }

  /** 使用生产日历右栏检查器，保证预览不再维护手绘摘要页。 */
  static void drawAccountCalendarInspector(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      boolean year,
      boolean percent,
      long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    AccountCalendarInspectorViewV1 view =
        new AccountCalendarInspectorViewV1(
            viewWidth, viewHeight, AccountFixtureContentV1.calendarInspector(year, percent));
    drawRetainedView(
        graphics, x, y, viewWidth, viewHeight, view, view.focusTargets(), animationTimeNanos);
  }

  private static void drawRetainedView(
      Graphics2D graphics,
      float x,
      float y,
      int viewWidth,
      int viewHeight,
      UiNode view,
      List<UiNode> focusTargets,
      long animationTimeNanos) {
    UiRoot root = new UiRoot(view);
    for (UiNode target : focusTargets) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(x), Math.round(y));
      clipped.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      UiRect viewport = UiRect.viewport(viewWidth, viewHeight);
      root.layout(viewport, context);
      root.paint(context);
    } finally {
      clipped.dispose();
    }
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
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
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
                  .displayArgb()));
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
