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
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountDashboardViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.DiagnosticsFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.StaleInspectorFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.AccountActivityModeV1;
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
        graphics,
        ticket.x(),
        ticket.y(),
        ticket.width(),
        ticket.height(),
        StaleInspectorFixtureContentV1.create(PreviewCopyV1::t));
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
        new AccountDashboardViewV1(
            viewWidth, viewHeight, AccountFixtureContentV1.dashboard(mode, ignored -> {}));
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
            viewWidth, viewHeight, AccountFixtureContentV1.calendar(year, percent, ignored -> {}));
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
    return DiagnosticsFixtureContentV1.page(PreviewCopyV1::t);
  }
}
