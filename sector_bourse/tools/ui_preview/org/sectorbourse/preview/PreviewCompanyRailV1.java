/*
 * 职责：为公司研究页 Java2D 示意实例化共享 CompanyRailFixtureContentV1、CompanyRailViewV1 与筛选浮窗。
 * 输入/输出：示意边界、候选/上市公司模式和固定时间输出离屏像素；不读取游戏、运行时或存档。
 * 不变量：预览只解析场景属性和绘制适配器，公司行、筛选、滚动及浮窗选项全部来自生产框架夹具。
 * 边界：只提供确定性示意内容；真实 BMFont/CJK、IME、DPI、GL 裁剪与点击由玩家主动实机确认。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyFilterPopoverV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的公司研究左栏入口。 */
final class PreviewCompanyRailV1 {
  private static final java.util.function.Consumer<String> NO_ACTION = ignored -> {};

  private PreviewCompanyRailV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean candidateMode,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    FilterState filter = FilterState.resolve();
    CompanyRailContentV1 content =
        CompanyRailFixtureContentV1.create(
            candidateMode,
            requestedRowCount(candidateMode),
            height,
            filter.factionActive,
            filter.industryActive,
            PreviewCopyV1::t,
            NO_ACTION);
    CompanyRailViewV1 view = new CompanyRailViewV1(width, height, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      if ("faction".equals(filter.openPopover) || "industry".equals(filter.openPopover)) {
        openFilterPopover(root, view, width, "faction".equals(filter.openPopover));
      }
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(clipped, view.portholeBounds(), animationTimeNanos);
    } finally {
      clipped.dispose();
    }
  }

  private static void openFilterPopover(
      UiRoot root, CompanyRailViewV1 view, int width, boolean factionFilter) {
    int filterIndex = factionFilter ? 0 : 1;
    if (!view.filterButton(filterIndex).bounds().isPositive()) {
      return;
    }
    // 浮窗必须通过同一个 UiRoot 的锚定层系统打开，才能复用生产控件的翻转、夹紧和点击关闭
    // 逻辑；单独平移绘制会再次制造一套与运行时不同的浮层布局。
    int popoverWidth = Math.max(1, Math.min(260, width - 12));
    int popoverHeight = CompanyRailFixtureContentV1.popoverHeight(factionFilter);
    CompanyFilterPopoverV1 popover =
        CompanyRailFixtureContentV1.popover(
            factionFilter,
            factionFilter ? "hegemony" : "mining",
            popoverWidth,
            PreviewCopyV1::t,
            NO_ACTION);
    root.openAnchoredLayer(
        UiLayerKindV1.POPOVER,
        popover,
        view.filterButton(filterIndex).bounds(),
        popoverWidth,
        popoverHeight,
        view.filterButton(filterIndex));
  }

  private static int requestedRowCount(boolean candidateMode) {
    String configured = System.getProperty("sxb.preview.companyRows", "").trim();
    if (configured.isEmpty()) {
      return candidateMode ? 12 : 10;
    }
    final int count;
    try {
      count = Integer.parseInt(configured);
    } catch (NumberFormatException failure) {
      throw new IllegalArgumentException("sxb.preview.companyRows must be an integer", failure);
    }
    if (count < 1 || count > 64) {
      throw new IllegalArgumentException("sxb.preview.companyRows must be in 1..64");
    }
    return count;
  }

  /** 预览属性只选择共享夹具的筛选变体，不改变任何筛选或浮窗布局公式。 */
  private static final class FilterState {
    private final boolean factionActive;
    private final boolean industryActive;
    private final String openPopover;

    private FilterState(boolean factionActive, boolean industryActive, String openPopover) {
      this.factionActive = factionActive;
      this.industryActive = industryActive;
      this.openPopover = openPopover;
    }

    private static FilterState resolve() {
      String configuredFilter =
          System.getProperty("sxb.preview.companyFilter", "").trim().toLowerCase(Locale.ROOT);
      String openPopover =
          System.getProperty("sxb.preview.companyFilterPopover", "")
              .trim()
              .toLowerCase(Locale.ROOT);
      String filterMode =
          !configuredFilter.isEmpty()
              ? configuredFilter
              : openPopover.isEmpty() ? "faction" : openPopover;
      return new FilterState(
          "faction".equals(filterMode)
              || "both".equals(filterMode)
              || "faction".equals(openPopover),
          "industry".equals(filterMode)
              || "both".equals(filterMode)
              || "industry".equals(openPopover),
          openPopover);
    }
  }
}
