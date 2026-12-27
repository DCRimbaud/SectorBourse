/*
 * 职责：为 Java2D 示意构造 ContextHeaderContentV1 样本并绘制共享 ContextHeaderViewV1 树。
 * 输入/输出：示意边界、工作区和动画时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：预览与运行时共享标题/主值/说明/状态/动作的布局、裁剪、形状和语义色，不保留直绘画法。
 * 边界：只提供确定性示意文案；真实字体、GL 裁剪、DPI 与点击手感必须由玩家主动实机确认。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的共享顶部上下文信息条入口。 */
final class PreviewContextHeaderV1 {
  private PreviewContextHeaderV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      ContextHeaderContentV1 content,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    ContextHeaderViewV1 view = new ContextHeaderViewV1(width, height, content);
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

  static ContextHeaderContentV1 contentFor(String workspace, boolean orderHistory) {
    switch (workspace == null ? "" : workspace) {
      case "MARKETS":
        return marketsContent();
      case "ORDERS":
        return ordersContent(orderHistory);
      case "ACCOUNT":
        return accountContent();
      case "COMPANY":
      case "COMPANY_CANDIDATE":
        return companyContent("COMPANY_CANDIDATE".equals(workspace));
      case "DIAGNOSTICS":
        return diagnosticsContent();
      case "TRADING":
      case "INPUT":
      default:
        return tradingContent();
    }
  }

  private static ContextHeaderContentV1 tradingContent() {
    return ContextHeaderContentV1.builder()
        .leading(
            PreviewCatalogSampleV1.DEFAULT_BUSINESS_TITLE, ContextHeaderContentV1.ToneV1.ACCENT)
        .leadingHighlights(
            new UiTextHighlightV1(
                PreviewCatalogSampleV1.DEFAULT_COMPANY, PlayerFactionColorPresetV1.PURPLE.argb()))
        .trailing(
            PreviewCatalogSampleV1.DEFAULT_PRICE,
            PreviewCatalogSampleV1.DEFAULT_DAY_DELTA
                + "  "
                + PreviewCatalogSampleV1.DEFAULT_DAY_CHANGE,
            ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(
            "买入 1367.10   卖出 1368.30   价差 1.20   现金余额 824.20K cr",
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            "持仓 100   持仓均价 1326.00   风险 健康   保证金比例 184.2%", ContextHeaderContentV1.ToneV1.SUCCESS)
        .action(
            new ContextHeaderContentV1.ActionV1(
                "preview-context-watchlist",
                "移除自选",
                true,
                false,
                ContextHeaderContentV1.ToneV1.INFO,
                PreviewContextHeaderV1::noOp))
        .build();
  }

  private static ContextHeaderContentV1 marketsContent() {
    return ContextHeaderContentV1.builder()
        .leading("行情概览", ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing("82 家上市公司", "51 上涨 / 27 下跌 / 4 平盘   待历史 0", ContextHeaderContentV1.ToneV1.INFO)
        .detail("观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%", ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("领涨 晶格材料集团 +4.80%   领跌 天工集团 -2.10%", ContextHeaderContentV1.ToneV1.INFO)
        .detailRightHighlights(
            new UiTextHighlightV1("晶格材料集团", PlayerFactionColorPresetV1.PURPLE.argb()),
            new UiTextHighlightV1("天工集团", PlayerFactionColorPresetV1.BLUE.argb()))
        .build();
  }

  private static ContextHeaderContentV1 ordersContent(boolean orderHistory) {
    if (orderHistory) {
      return ContextHeaderContentV1.builder()
          .leading("订单管理", ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing("126 笔订单历史", "已完成 4 / 已撤销 2 / 已过期 1", ContextHeaderContentV1.ToneV1.INFO)
          .detail("历史订单只读 · 按创建顺序稳定显示", ContextHeaderContentV1.ToneV1.MUTED)
          .detailRight("风险 健康", ContextHeaderContentV1.ToneV1.SUCCESS)
          .build();
    }
    return ContextHeaderContentV1.builder()
        .leading("订单管理", ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing("7 笔活动委托", "126 笔订单历史", ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            "买入 4   卖出 3   订单预占 12.45K cr   现金余额 824.20K cr", ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("风险 健康", ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  private static ContextHeaderContentV1 accountContent() {
    return ContextHeaderContentV1.builder()
        .leading("账户与风险", ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing("净资产 1.24M cr", "可提取 612.40K cr", ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            "现金余额 824.20K cr   订单预占 12.45K cr   持仓价值 415.80K cr",
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("风险 健康   保证金比例 184.2%", ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  private static ContextHeaderContentV1 companyContent(boolean candidate) {
    ContextHeaderContentV1.BuilderV1 builder =
        ContextHeaderContentV1.builder()
            .leading(
                "公司研究 · "
                    + (candidate
                        ? PreviewCatalogSampleV1.CANDIDATE_COMPANY
                        : PreviewCatalogSampleV1.DEFAULT_COMPANY),
                ContextHeaderContentV1.ToneV1.ACCENT)
            .leadingHighlights(
                new UiTextHighlightV1(
                    candidate
                        ? PreviewCatalogSampleV1.CANDIDATE_COMPANY
                        : PreviewCatalogSampleV1.DEFAULT_COMPANY,
                    PlayerFactionColorPresetV1.PURPLE.argb()));
    if (candidate) {
      return builder
          .trailing(
              PreviewCatalogSampleV1.CANDIDATE_SHORT_STATUS,
              "当前存档暂无上市标的",
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              "所属势力 "
                  + PreviewCatalogSampleV1.CANDIDATE_FACTION
                  + "   行业 "
                  + PreviewCatalogSampleV1.CANDIDATE_CATEGORY
                  + "   目录状态 "
                  + PreviewCatalogSampleV1.CANDIDATE_CATALOG_STATUS,
              ContextHeaderContentV1.ToneV1.MUTED)
          .build();
    }
    return builder
        .trailing(
            "最新 " + PreviewCatalogSampleV1.DEFAULT_PRICE,
            PreviewCatalogSampleV1.DEFAULT_DAY_CHANGE,
            ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(
            "所属势力 "
                + PreviewCatalogSampleV1.DEFAULT_FACTION
                + "   行业 "
                + PreviewCatalogSampleV1.DEFAULT_SECTOR
                + "   上市状态 正常   统计周期 12   覆盖市场 6",
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("数据覆盖率 92.4%", ContextHeaderContentV1.ToneV1.INFO)
        .build();
  }

  private static ContextHeaderContentV1 diagnosticsContent() {
    return ContextHeaderContentV1.builder()
        .leading("系统诊断", ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing("系统正常", "保存可用 · 写入已开启", ContextHeaderContentV1.ToneV1.SUCCESS)
        .detail("82 家上市公司   7 笔活动委托   4 持仓批次   风险 健康", ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("日志与导出可用", ContextHeaderContentV1.ToneV1.INFO)
        .build();
  }

  private static void noOp() {
    return;
  }
}
