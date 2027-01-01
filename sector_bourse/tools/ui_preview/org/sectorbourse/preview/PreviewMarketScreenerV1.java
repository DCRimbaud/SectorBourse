/*
 * 职责：把共享市场筛选器夹具安装到生产 retained 页面、排行浮层与检查器，并输出 Java2D 示意像素。
 * 输入/输出：画布边界与预览属性选择页面状态；行业热力图的剩余空间通过生产 View 报告的开口叠加统一舷窗环境。
 * 不构造第二套 Content、列表、热力图或检查器。
 * 边界：只做预览属性解析、紧凑英文短名与像素后端适配；真实动作和布局全部来自共享生产组件。
 * 失败语义：非法尺寸由共享 View 拒绝；文本越界、缺失翻译与动作未登记由预览/生产门禁直接失败。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRankingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;

/** 行情页共享 retained 页面的 Java2D 适配入口。 */
final class PreviewMarketScreenerV1 {
  private PreviewMarketScreenerV1() {}

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    drawMain(graphics, x, y, width, height, 0L);
  }

  static void drawMain(
      Graphics2D graphics, float x, float y, float width, float height, long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    MarketScreenerViewV1 view =
        new MarketScreenerViewV1(viewWidth, viewHeight, marketContent(viewWidth, viewHeight));
    UiRoot root = new UiRoot(view);
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(x), Math.round(y));
      viewGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, animationTimeNanos);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      root.paint(context);
      // 与公司页/订单页共用唯一环境适配器：生产 View 负责报告并挖空真实开口，
      // 离屏渲染只在同一开口内补 Campaign 星图与金属框，不维护第二套舷窗布局。
      PreviewReadOnlyDataV1.paintPorthole(viewGraphics, view.portholeBounds(), animationTimeNanos);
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
        new MarketRankingOverlayPanelV1(panelWidth, panelHeight, content, "关闭", () -> {}, () -> {});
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
      // 运行时宿主会在 openLayer 后再执行一次带真实字体度量的布局；这里必须复跑同一 context，
      // 否则中文源串按 FALLBACK 宽度排完，绘制阶段翻成英文后才发现溢出。
      root.layout(viewport, context);
      for (UiNode target : overlay.focusTargets()) {
        root.registerFocusTarget(target);
      }
      root.requestFocus(overlay.closeButton());
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  static ReadOnlyDataContentV1 inspectorContent() {
    return MarketScreenerFixtureContentV1.inspectorContent(ignored -> {});
  }

  static MarketScreenerContentV1 marketContent(int ignoredViewWidth, int viewHeight) {
    boolean heatmap =
        "heatmap".equalsIgnoreCase(System.getProperty("sxb.preview.marketView", "list"));
    boolean companyHeatmap =
        heatmap
            && "company"
                .equalsIgnoreCase(System.getProperty("sxb.preview.marketHeatmapScope", "industry"));
    MarketScreenerFixtureContentV1.ModeV1 mode =
        companyHeatmap
            ? MarketScreenerFixtureContentV1.ModeV1.COMPANY_HEATMAP
            : heatmap
                ? MarketScreenerFixtureContentV1.ModeV1.SECTOR_HEATMAP
                : MarketScreenerFixtureContentV1.ModeV1.LIST;
    return MarketScreenerFixtureContentV1.create(
        mode, viewHeight, ignored -> {}, PreviewCopyV1::compactLeaderName);
  }
}
