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
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyFilterPopoverV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.RailScrollV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiProductionDataChainV1;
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
      String openPopover =
          System.getProperty("sxb.preview.companyFilterPopover", "")
              .trim()
              .toLowerCase(Locale.ROOT);
      if ("faction".equals(openPopover) || "industry".equals(openPopover)) {
        openFilterPopover(root, view, width, "faction".equals(openPopover));
      }
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(clipped, view.portholeBounds(), animationTimeNanos);
    } finally {
      clipped.dispose();
    }
  }

  static CompanyRailContentV1 sampleContent(boolean candidateMode) {
    // 显式筛选属性决定筛选后的常驻选择条；只打开浮窗时沿用当前筛选，避免两个浮窗场景
    // 同时把势力和行业都标成已选，导致预览看起来比真实交互多出一个条件。
    String configuredFilter =
        System.getProperty("sxb.preview.companyFilter", "").trim().toLowerCase(Locale.ROOT);
    String openPopover =
        System.getProperty("sxb.preview.companyFilterPopover", "").trim().toLowerCase(Locale.ROOT);
    String filterMode =
        !configuredFilter.isEmpty()
            ? configuredFilter
            : openPopover.isEmpty() ? "faction" : openPopover;
    boolean factionActive =
        "faction".equals(filterMode) || "both".equals(filterMode) || "faction".equals(openPopover);
    boolean industryActive =
        "industry".equals(filterMode)
            || "both".equals(filterMode)
            || "industry".equals(openPopover);
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "preview-company-search",
            "",
            PreviewCopyV1.t("搜索公司、行业或势力"),
            PreviewCopyV1.t("查找"),
            true,
            PreviewCompanyRailV1::noOp,
            ignored -> PreviewCompanyRailV1.noOp(),
            ignored -> PreviewCompanyRailV1.noOp(),
            PreviewCompanyRailV1::noOp);
    List<CompanyRailContentV1.ActionV1> filters =
        Arrays.asList(
            action("preview-company-faction", PreviewCopyV1.t("势力"), factionActive),
            action("preview-company-industry", PreviewCopyV1.t("行业"), industryActive),
            action("preview-company-status", PreviewCopyV1.t("状态"), false));
    List<CompanyRailContentV1.SelectionV1> selections = new ArrayList<>();
    if (factionActive) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "faction",
              PreviewCopyV1.t("势力"),
              PreviewCopyV1.t("霸主"),
              CompanyRailContentV1.ToneV1.ACCENT));
    }
    if (industryActive) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "industry",
              PreviewCopyV1.t("行业"),
              PreviewCopyV1.t("采矿"),
              CompanyRailContentV1.ToneV1.ACCENT));
    }
    CompanyRailContentV1.ActionV1 clearAction =
        factionActive || industryActive
            ? action("company-clear-filters", PreviewCopyV1.t("清除"), false)
            : null;
    String[] names =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_NAMES
            : new String[] {
              "科尔文材料集团",
              "晶格材料集团",
              "奥雷利安工业集团",
              "哈尔登民生集团",
              "三相基因集团",
              "速子矢量集团",
              "远洋系统集团",
              "深锚资源系统",
              "天工集团",
              "圣化金属合作社"
            };
    String[] statuses =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_SHORT_STATUSES
            : new String[] {
              "上市", "上市", "上市", "上市", "上市",
              "上市", "上市", "停牌", "上市", "上市"
            };
    String[] tickers =
        candidateMode
            ? null
            : new String[] {"CMG", "LMC", "AIG", "HCL", "TGG", "TVG", "OSG", "DRS", "TGG", "SMC"};
    String[] sectors =
        candidateMode
            ? null
            : new String[] {"采矿", "资源", "工业", "民生", "生医", "防务", "物流", "采矿", "制造", "精炼"};
    String configuredRows = System.getProperty("sxb.preview.companyRows", "").trim();
    int rowCount = configuredRows.isEmpty() ? names.length : requestedRowCount(configuredRows);
    String selectedName =
        candidateMode
            ? PreviewCatalogSampleV1.CANDIDATE_COMPANY
            : PreviewCatalogSampleV1.DEFAULT_COMPANY;
    List<CompanyRailContentV1.RowV1> rows = new ArrayList<CompanyRailContentV1.RowV1>(rowCount);
    for (int index = 0; index < rowCount; index++) {
      String sourceName =
          index < names.length
              ? names[index]
              : PreviewCatalogSampleV1.PUBLIC_NAMES[
                  index % PreviewCatalogSampleV1.PUBLIC_NAMES.length];
      String sourceStatus =
          index < statuses.length
              ? statuses[index]
              : PreviewCatalogSampleV1.PUBLIC_LIFECYCLES[
                  index % PreviewCatalogSampleV1.PUBLIC_LIFECYCLES.length];
      // 行名和状态必须在构造 retained 控件前转换成目标语言，否则英文行宽仍按中文测量，
      // 到绘制阶段再做逐字翻译会把公司名预先挤成省略号。
      String name = PreviewCopyV1.t(sourceName);
      String status = PreviewCopyV1.t(sourceStatus);
      String subtitle =
          candidateMode
              ? "AAB · " + PreviewCopyV1.t(PreviewCatalogSampleV1.CANDIDATE_CATEGORY)
              : (index < tickers.length
                      ? tickers[index]
                      : PreviewCatalogSampleV1.PUBLIC_TICKERS[
                          index % PreviewCatalogSampleV1.PUBLIC_TICKERS.length])
                  + " · "
                  + PreviewCopyV1.t(
                      index < sectors.length
                          ? sectors[index]
                          : PreviewCatalogSampleV1.PUBLIC_SECTORS[
                              index % PreviewCatalogSampleV1.PUBLIC_SECTORS.length]);
      rows.add(
          new CompanyRailContentV1.RowV1(
              "preview-company-" + index,
              name,
              subtitle,
              status,
              tone(sourceStatus),
              sourceName.equals(selectedName),
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .displayArgb(),
              PreviewCompanyRailV1::noOp));
    }
    RailScrollV1 scroll =
        rowCount > 12
            ? new RailScrollV1(0, 12, rowCount, ignored -> PreviewCompanyRailV1.noOp())
            : null;
    return CompanyRailContentV1.builder()
        .title(PreviewCopyV1.t("公司列表"))
        .countText(Integer.toString(rowCount))
        .columns("", "")
        .search(search)
        .filters(filters)
        .selections(selections)
        .clearAction(clearAction)
        .scroll(scroll)
        .rows(rows)
        .emptyMessage(PreviewCopyV1.t("当前没有可查看的上市公司。"))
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

  private static void openFilterPopover(
      UiRoot root, CompanyRailViewV1 view, int width, boolean factionFilter) {
    int filterIndex = factionFilter ? 0 : 1;
    if (!view.filterButton(filterIndex).bounds().isPositive()) {
      return;
    }
    // 浮窗必须通过同一个 UiRoot 的锚定层系统打开，才能复用生产控件的翻转、夹紧和点击关闭
    // 逻辑；单独平移绘制会再次制造一套与运行时不同的浮层布局。
    List<CompanyFilterPopoverV1.OptionV1> options = new ArrayList<>();
    options.add(
        new CompanyFilterPopoverV1.OptionV1(
            "",
            PreviewCopyV1.t(factionFilter ? "全部势力" : "全部行业"),
            false,
            PreviewCompanyRailV1::noOp));
    String[] labels =
        factionFilter ? new String[] {"霸主", "英仙座联盟", "独立"} : new String[] {"采矿", "精炼", "重工业", "农业"};
    for (String label : labels) {
      boolean selected = factionFilter ? "霸主".equals(label) : "采矿".equals(label);
      options.add(
          new CompanyFilterPopoverV1.OptionV1(
              label, PreviewCopyV1.t(label), selected, PreviewCompanyRailV1::noOp));
    }
    int popoverWidth = Math.max(1, Math.min(260, width - 12));
    int popoverHeight = Math.max(86, Math.min(280, 16 + 22 + 6 + options.size() * 32));
    CompanyFilterPopoverV1 popover =
        new CompanyFilterPopoverV1(
            popoverWidth,
            popoverHeight,
            PreviewCopyV1.t(factionFilter ? "势力" : "行业"),
            UiProductionDataChainV1.COMPANY_FILTER_OPTION_BINDING,
            options);
    root.openAnchoredLayer(
        UiLayerKindV1.POPOVER,
        popover,
        view.filterButton(filterIndex).bounds(),
        popoverWidth,
        popoverHeight,
        view.filterButton(filterIndex));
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
