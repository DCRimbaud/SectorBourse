/*
 * 职责：为公司研究页 Java2D 示意构造 CompanyRailContentV1 样本并绘制共享 CompanyRailViewV1。
 * 输入/输出：示意边界、候选/上市公司模式和固定时间输出离屏像素；不读取游戏、运行时或存档。
 * 不变量：运行时与预览共享搜索框、筛选按钮、列头、行槽、状态列、分页和长文本省略。
 * 边界：只提供确定性示意内容；真实 BMFont/CJK、IME、DPI、GL 裁剪与点击由玩家主动实机确认。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.RailScrollV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的公司研究左栏入口。 */
final class PreviewCompanyRailV1 {
  private PreviewCompanyRailV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean candidateMode,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    CompanyRailViewV1 view = new CompanyRailViewV1(width, height, sampleContent(candidateMode));
    UiRoot root = new UiRoot(view);
    for (org.sectorbourse.adapters.starsector.ui.framework.UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(clipped, view.portholeBounds(), animationTimeNanos);
    } finally {
      clipped.dispose();
    }
  }

  static CompanyRailContentV1 sampleContent(boolean candidateMode) {
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "preview-company-search",
            "",
            "搜索公司、行业或势力",
            "查找",
            true,
            PreviewCompanyRailV1::noOp,
            ignored -> PreviewCompanyRailV1.noOp(),
            ignored -> PreviewCompanyRailV1.noOp(),
            PreviewCompanyRailV1::noOp);
    List<CompanyRailContentV1.ActionV1> filters =
        Arrays.asList(
            action("preview-company-faction", "势力", false),
            action("preview-company-industry", "行业", false),
            action("preview-company-status", "状态", false));
    String[] names =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_NAMES
            : new String[] {
              PreviewCatalogSampleV1.PUBLIC_NAMES[3],
              PreviewCatalogSampleV1.PUBLIC_NAMES[0],
              PreviewCatalogSampleV1.PUBLIC_NAMES[4],
              PreviewCatalogSampleV1.PUBLIC_NAMES[5],
              PreviewCatalogSampleV1.PUBLIC_NAMES[6],
              PreviewCatalogSampleV1.PUBLIC_NAMES[7],
              PreviewCatalogSampleV1.PUBLIC_NAMES[8],
              PreviewCatalogSampleV1.PUBLIC_NAMES[18],
              PreviewCatalogSampleV1.PUBLIC_NAMES[19],
              PreviewCatalogSampleV1.PUBLIC_NAMES[1]
            };
    String[] statuses =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_SHORT_STATUSES
            : new String[] {
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[3],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[0],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[4],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[5],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[6],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[7],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[8],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[18],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[19],
              PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[1]
            };
    String configuredRows = System.getProperty("sxb.preview.companyRows", "").trim();
    int rowCount = configuredRows.isEmpty() ? names.length : requestedRowCount(configuredRows);
    String selectedName =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_COMPANY
            : PreviewCatalogSampleV1.DEFAULT_COMPANY;
    List<CompanyRailContentV1.RowV1> rows = new ArrayList<CompanyRailContentV1.RowV1>(rowCount);
    for (int index = 0; index < rowCount; index++) {
      String name =
          index < names.length
              ? names[index]
              : PreviewCatalogSampleV1.PUBLIC_NAMES[
                  index % PreviewCatalogSampleV1.PUBLIC_NAMES.length];
      String status =
          index < statuses.length
              ? statuses[index]
              : PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[
                  index % PreviewCatalogSampleV1.PUBLIC_LIFECYCLES.length];
      rows.add(
          new CompanyRailContentV1.RowV1(
              "preview-company-" + index,
              name,
              status,
              tone(status),
              name.equals(selectedName),
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .argb(),
              PreviewCompanyRailV1::noOp));
    }
    RailScrollV1 scroll =
        rowCount > 12
            ? new RailScrollV1(0, 12, rowCount, ignored -> PreviewCompanyRailV1.noOp())
            : null;
    return CompanyRailContentV1.builder()
        .title("公司列表")
        .countText(Integer.toString(rowCount))
        .columns("公司", "状态")
        .search(search)
        .filters(filters)
        .scroll(scroll)
        .rows(rows)
        .emptyMessage("当前没有可查看的上市公司。")
        .build();
  }

  private static CompanyRailContentV1.ActionV1 action(String id, String label, boolean selected) {
    return new CompanyRailContentV1.ActionV1(
        id,
        label,
        true,
        selected,
        selected ? CompanyRailContentV1.ToneV1.ACCENT : CompanyRailContentV1.ToneV1.MUTED,
        PreviewCompanyRailV1::noOp);
  }

  private static int requestedRowCount(String configured) {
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

  private static CompanyRailContentV1.ToneV1 tone(String status) {
    if ("上市".equals(status)) {
      return CompanyRailContentV1.ToneV1.SUCCESS;
    }
    if ("停牌".equals(status)) {
      return CompanyRailContentV1.ToneV1.WARNING;
    }
    if ("退市".equals(status)) {
      return CompanyRailContentV1.ToneV1.CRITICAL;
    }
    if ("待上市".equals(status)) {
      return CompanyRailContentV1.ToneV1.INFO;
    }
    if ("已批准".equals(status) || "审核中".equals(status) || "待挂牌".equals(status)) {
      return CompanyRailContentV1.ToneV1.ACCENT;
    }
    return CompanyRailContentV1.ToneV1.MUTED;
  }

  private static void noOp() {
    return;
  }
}
