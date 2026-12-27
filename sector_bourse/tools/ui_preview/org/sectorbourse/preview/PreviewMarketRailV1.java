/*
 * 职责：为 Java2D 示意构造 MarketRailContentV1 样本并绘制共享 MarketRailViewV1 树。
 * 输入/输出：示意边界、分组/筛选模式和动画时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：预览与运行时共享页签、控制按钮、双行信息、列宽、自选加减号和裁剪，不保留迷你图或直绘轨道。
 * 边界：只提供确定性示意数据；真实字体、DPI、GL 裁剪、滚动和命中选择必须由玩家主动实机确认。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的共享左侧自选/股票轨道入口。 */
final class PreviewMarketRailV1 {
  private PreviewMarketRailV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean grouped,
      boolean screener,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    MarketRailViewV1 view =
        new MarketRailViewV1(width, height, sampleContent(width, height, grouped, screener));
    UiRoot root = new UiRoot(view);
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  static MarketRailContentV1 sampleContent(
      int width, int height, boolean grouped, boolean screener) {
    boolean controlsVisible = !screener;
    boolean defaultWatchlist = !screener;
    List<MarketRailContentV1.ActionV1> tabs =
        Arrays.asList(
            action("preview-tab-watch", "自选", true, defaultWatchlist, false),
            action("preview-tab-stock", "股票", true, !defaultWatchlist, false),
            action("preview-tab-position", "持仓", true, false, false));
    List<MarketRailContentV1.ActionV1> controls = new ArrayList<MarketRailContentV1.ActionV1>();
    if (controlsVisible) {
      controls.add(action("preview-control-change", "涨跌", true, true, false));
      controls.add(action("preview-control-cap", "市值", true, false, false));
      controls.add(action("preview-control-group", "势力", true, grouped, false));
      controls.add(action("preview-control-period", "周涨跌 >", true, false, false));
    }
    int capacity =
        Math.min(
            PreviewCatalogSampleV1.PUBLIC_NAMES.length,
            MarketRailViewV1.rowCapacity(Math.max(1, height), controlsVisible));
    List<MarketRailContentV1.RowV1> rows =
        new ArrayList<MarketRailContentV1.RowV1>(defaultWatchlist ? 0 : capacity);
    List<Integer> order = new ArrayList<Integer>();
    for (int index = 0; index < PreviewCatalogSampleV1.PUBLIC_NAMES.length; index++) {
      order.add(index);
    }
    if (grouped) {
      order.sort(
          Comparator.comparing((Integer index) -> PreviewCatalogSampleV1.PUBLIC_FACTIONS[index])
              .thenComparing(index -> PreviewCatalogSampleV1.PUBLIC_NAMES[index]));
    }
    String selectedName =
        screener ? PreviewCatalogSampleV1.PUBLIC_NAMES[0] : PreviewCatalogSampleV1.DEFAULT_COMPANY;
    for (int index = 0; index < (defaultWatchlist ? 0 : capacity); index++) {
      int source = order.get(index);
      String name = PreviewCatalogSampleV1.PUBLIC_NAMES[source];
      String ticker = PreviewCatalogSampleV1.PUBLIC_TICKERS[source];
      String faction = PreviewCatalogSampleV1.PUBLIC_FACTIONS[source];
      String meta = faction + " · " + ticker;
      String price = PreviewCatalogSampleV1.PUBLIC_PRICES[source];
      String change = PreviewCatalogSampleV1.PUBLIC_WEEK_CHANGES[source];
      boolean selected = name.equals(selectedName);
      boolean watched =
          name.equals(PreviewCatalogSampleV1.DEFAULT_COMPANY) || name.equals("三相基因集团");
      int nameColor =
          PlayerFactionColorPresetV1.values()[source % PlayerFactionColorPresetV1.values().length]
              .argb();
      rows.add(
          new MarketRailContentV1.RowV1(
              "preview-row-" + source,
              name,
              price,
              meta,
              change,
              !change.startsWith("-")
                  ? MarketRailContentV1.ToneV1.POSITIVE
                  : MarketRailContentV1.ToneV1.NEGATIVE,
              "股票",
              MarketRailContentV1.ToneV1.ACCENT,
              selected,
              watched,
              nameColor,
              PreviewMarketRailV1::noOp,
              PreviewMarketRailV1::noOp));
    }
    int pageCount =
        defaultWatchlist
            ? 1
            : Math.max(
                1,
                (PreviewCatalogSampleV1.PUBLIC_NAMES.length + Math.max(1, capacity) - 1)
                    / Math.max(1, capacity));
    MarketRailContentV1.PagerV1 pager =
        pageCount <= 1
            ? null
            : new MarketRailContentV1.PagerV1(
                "1/" + pageCount,
                false,
                true,
                PreviewMarketRailV1::noOp,
                PreviewMarketRailV1::noOp);
    return MarketRailContentV1.builder()
        .title("自选行情")
        .countText(
            defaultWatchlist ? "0" : Integer.toString(PreviewCatalogSampleV1.PUBLIC_NAMES.length))
        .pager(pager)
        .columns("公司", "最新", "周涨跌")
        .tabs(tabs)
        .controls(controls)
        .rows(rows)
        .emptyMessage("自选列表为空。")
        .build();
  }

  private static MarketRailContentV1.ActionV1 action(
      String id, String label, boolean enabled, boolean selected, boolean muted) {
    return new MarketRailContentV1.ActionV1(
        id,
        label,
        enabled,
        selected,
        muted
            ? MarketRailContentV1.ToneV1.MUTED
            : selected ? MarketRailContentV1.ToneV1.ACCENT : MarketRailContentV1.ToneV1.MUTED,
        PreviewMarketRailV1::noOp);
  }

  private static void noOp() {
    return;
  }
}
