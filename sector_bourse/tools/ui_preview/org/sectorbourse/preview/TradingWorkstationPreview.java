/*
 * 职责：使用与产品相同的 TradingWorkstationLayoutV1 和配色，离屏渲染交易工作台 PNG。
 * 边界：只用于视觉预检，不执行交易、不加载 Starsector、不替代游戏内 TooltipMaker/GL 实机门禁；
 * 默认固定动画时间桶，品牌相位和 hover 证据可按属性重复生成。
 * 失败语义：参数非法或输出目录不可写时以非零退出；成功时输出绝对路径和视口尺寸。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.preview;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;
import org.sectorbourse.adapters.starsector.ui.framework.AccountFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyNewsDetailOverlayV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.SectorBreadthTableViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationContrastV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.WorkspaceId;

/** 交易工作台的 Java2D 离屏视觉预检渲染器。 */
public final class TradingWorkstationPreview {
  enum Workspace {
    TRADING("trading", true),
    MARKETS("markets", true),
    ORDERS("orders", true),
    ACCOUNT("account", true),
    COMPANY("company", true),
    COMPANY_CANDIDATE("company-candidate", true),
    DIAGNOSTICS("diagnostics", false),
    PORTHOLE("porthole", true),
    COMPANY_MIGRATION("company-migration", true),
    COMPANY_MIGRATION_BLOCKED("company-migration-blocked", true),
    COMPANY_MIGRATION_FAILED("company-migration-failed", true),
    EXIT_PLAN("exit-plan", true),
    INPUT("input", true);

    private final String id;
    private final boolean playerPreviewRequired;

    Workspace(String id, boolean playerPreviewRequired) {
      this.id = id;
      this.playerPreviewRequired = playerPreviewRequired;
    }

    String id() {
      return id;
    }

    /** 玩家可见页面必须由注册表自动生成中英文预览；开发者诊断页明确排除。 */
    boolean requiresPlayerPreview() {
      return playerPreviewRequired;
    }

    /** 供统一预览注册表自检未知工作区，避免脚本与枚举支持范围漂移。 */
    static boolean supports(String value) {
      String normalized = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
      for (Workspace workspace : values()) {
        if (workspace.id.equals(normalized)) {
          return true;
        }
      }
      return false;
    }

    private static Workspace parse(String value) {
      String normalized = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
      for (Workspace workspace : values()) {
        if (workspace.id.equals(normalized)) {
          return workspace;
        }
      }
      throw new IllegalArgumentException("unknown preview workspace: " + value);
    }
  }

  private static final int MASTER_SUPERSAMPLE = 2;
  private static final boolean REDESIGN_PREVIEW = Boolean.getBoolean("sxb.preview.redesign");
  private static final CompanyResearchSectionV1 COMPANY_RESEARCH_SECTION =
      parseCompanyResearchSection(System.getProperty("sxb.preview.companySection", "overview"));
  private static final boolean COMPANY_NEWS_DETAIL =
      Boolean.getBoolean("sxb.preview.companyNewsDetail");

  private TradingWorkstationPreview() {}

  private static CompanyResearchSectionV1 parseCompanyResearchSection(String value) {
    String normalized =
        value == null ? "overview" : value.trim().toLowerCase(java.util.Locale.ROOT);
    for (CompanyResearchSectionV1 section : CompanyResearchSectionV1.ordered()) {
      if (section.id().equals(normalized)) {
        return section;
      }
    }
    throw new IllegalArgumentException("unknown company preview section: " + value);
  }

  /** 渲染一个指定尺寸的交易工作台预览。 */
  public static void main(String[] args) throws IOException {
    if (args.length < 3 || args.length > 5) {
      throw new IllegalArgumentException(
          "usage: <width> <height> <output.png> [workspace] "
              + "[grouped|history|drawer-closed|stale-inspector]");
    }
    PriceChartPreviewTransportV1.install();
    configureDirectionColors();
    verifyContrastGate();
    int width = Integer.parseInt(args[0]);
    int height = Integer.parseInt(args[1]);
    File output = new File(args[2]).getAbsoluteFile();
    if (REDESIGN_PREVIEW) {
      enforceCanonicalPreviewOutput(output);
    }
    Workspace workspace = Workspace.parse(args.length >= 4 ? args[3] : "trading");
    boolean grouped =
        args.length >= 4
            && Workspace.parse(args[3]) == Workspace.MARKETS
            && args.length == 5
            && "grouped".equalsIgnoreCase(args[4]);
    boolean drawerClosed = args.length == 5 && "drawer-closed".equalsIgnoreCase(args[4]);
    boolean showStaleInspector = args.length == 5 && "stale-inspector".equalsIgnoreCase(args[4]);
    // 场景注册表通过属性传递“历史订单”；命令行 extra 仅保留兼容，两套入口必须落同一状态。
    boolean orderHistory =
        workspace == Workspace.ORDERS
            && (Boolean.getBoolean("sxb.preview.ordersHistory")
                || (args.length == 5 && "history".equalsIgnoreCase(args[4])));
    File parent = output.getParentFile();
    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
      throw new IOException("could not create output directory: " + parent);
    }
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = image.createGraphics();
    try {
      configure(graphics);
      render(
          graphics,
          width,
          height,
          workspace,
          grouped,
          drawerClosed,
          showStaleInspector,
          orderHistory);
    } finally {
      graphics.dispose();
    }
    if (!ImageIO.write(image, "png", output)) {
      throw new IOException("no PNG writer available");
    }
    System.out.println(
        output.getAbsolutePath() + " (" + width + "x" + height + ", " + workspace.id + ")");
  }

  private static void verifyContrastGate() {
    TradingWorkstationContrastV1.AuditV1 audit = TradingWorkstationContrastV1.audit();
    System.out.println(audit.summary());
    if (!audit.passed()) {
      throw new IllegalStateException("contrast gate failed:\n" + audit.failureReport());
    }
  }

  /**
   * 重做预览只能写入仓库的唯一版本目录，避免临时试验图与正式图集混在一起。
   *
   * <p>允许从仓库根或 `sector_bourse` 子目录启动，但最终路径必须位于 `docs/assets/previews/v0.10.1-preview` 之下。
   */
  private static void enforceCanonicalPreviewOutput(File output) throws IOException {
    Path normalizedOutput = output.toPath().toAbsolutePath().normalize();
    Path workingDirectory = Paths.get("").toAbsolutePath().normalize();
    Path[] allowedRoots = {
      workingDirectory.resolve("docs/assets/previews/v0.10.1-preview").normalize(),
      workingDirectory.resolve("sector_bourse/docs/assets/previews/v0.10.1-preview").normalize()
    };
    for (Path allowedRoot : allowedRoots) {
      if (normalizedOutput.startsWith(allowedRoot)) {
        return;
      }
    }
    throw new IOException(
        "Redesign previews must be written under docs/assets/previews/v0.10.1-preview: "
            + normalizedOutput);
  }

  private static void configure(Graphics2D graphics) {
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    graphics.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    graphics.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
  }

  private static BufferedImage downsampleMaster(BufferedImage source, int width, int height) {
    BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = result.createGraphics();
    try {
      configure(graphics);
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      graphics.drawImage(source, 0, 0, width, height, null);
    } finally {
      graphics.dispose();
    }
    return result;
  }

  private static void render(
      Graphics2D targetGraphics,
      int targetWidth,
      int targetHeight,
      Workspace workspace,
      boolean grouped,
      boolean drawerClosed,
      boolean showStaleInspector,
      boolean orderHistory)
      throws IOException {
    int width = targetWidth;
    int height = targetHeight;
    int masterWidth = width * MASTER_SUPERSAMPLE;
    int masterHeight = height * MASTER_SUPERSAMPLE;
    BufferedImage masterImage =
        new BufferedImage(masterWidth, masterHeight, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = masterImage.createGraphics();
    configure(graphics);
    graphics.scale(MASTER_SUPERSAMPLE, MASTER_SUPERSAMPLE);
    long frameTimeNanos = Long.getLong("sxb.preview.animationTimeNanos", 0L);
    boolean hoverNavigation =
        Boolean.getBoolean("sxb.preview.hoverNavigation")
            || Boolean.getBoolean("sxb.preview.hoverBrand");
    boolean hoverChart = Boolean.getBoolean("sxb.preview.chartHover");

    TradingWorkstationLayoutV1.Bounds window =
        TradingWorkstationLayoutV1.centeredWindow(targetWidth, targetHeight);
    float renderScale = TradingWorkstationLayoutV1.uniformScaleFor(window.width(), window.height());
    int insetX = Math.round(window.x());
    int insetY = Math.round(window.y());
    Workspace shellWorkspace =
        workspace == Workspace.EXIT_PLAN || isCompanyMigrationWorkspace(workspace)
            ? Workspace.TRADING
            : workspace;
    // 观景台运行时由 TradingTerminalWorkstationLayoutV1.shouldShowInspector() 隐藏右侧检查器，
    // 把整个剩余宽度让给舷窗。预览必须采用同一可见性规则，否则会预览出实机不存在的侧栏占位。
    boolean inspectorVisible = !drawerClosed && shellWorkspace != Workspace.PORTHOLE;
    TradingWorkstationLayoutV1 layout;
    TradingWorkstationLayoutV1.Bounds inspectorBounds;
    try {
      // 运行时固定 1920×1080 逻辑画布，再统一缩放到居中工作台窗口。
      layout =
          TradingWorkstationLayoutV1.resolve(
              TradingWorkstationLayoutV1.BASE_WIDTH,
              TradingWorkstationLayoutV1.BASE_HEIGHT,
              shellWorkspace == Workspace.ACCOUNT,
              shellWorkspace == Workspace.TRADING || shellWorkspace == Workspace.INPUT,
              shellWorkspace == Workspace.TRADING
                  || shellWorkspace == Workspace.INPUT
                  || shellWorkspace == Workspace.MARKETS
                  || isCompanyWorkspace(shellWorkspace),
              inspectorVisible);
      inspectorBounds = inspectorVisible ? layout.ticket() : null;
      Graphics2D shell = (Graphics2D) graphics.create();
      try {
        shell.translate(insetX, insetY);
        shell.scale(renderScale, renderScale);
        renderShell(
            shell,
            layout,
            inspectorBounds,
            shellWorkspace,
            grouped,
            inspectorVisible,
            orderHistory,
            showStaleInspector,
            true,
            frameTimeNanos,
            hoverNavigation,
            hoverChart);
        if (workspace == Workspace.EXIT_PLAN) {
          PreviewTradingControlsV1.drawExitPlanModal(shell, layout, frameTimeNanos);
        }
        if (isCompanyMigrationWorkspace(workspace)) {
          PreviewCompanyCatalogMigrationV1.draw(
              shell, layout, companyMigrationPreviewState(workspace), frameTimeNanos);
        }
        if (marketRankingPreviewActive(workspace)) {
          drawMarketRankingPreview(shell, layout);
        }
      } finally {
        shell.dispose();
      }
      BufferedImage masterBaseline =
          new BufferedImage(masterWidth, masterHeight, BufferedImage.TYPE_INT_ARGB);
      Graphics2D baselineGraphics = masterBaseline.createGraphics();
      try {
        configure(baselineGraphics);
        baselineGraphics.scale(MASTER_SUPERSAMPLE, MASTER_SUPERSAMPLE);
        Graphics2D baselineShell = (Graphics2D) baselineGraphics.create();
        try {
          baselineShell.translate(insetX, insetY);
          baselineShell.scale(renderScale, renderScale);
          renderShell(
              baselineShell,
              layout,
              inspectorBounds,
              shellWorkspace,
              grouped,
              inspectorVisible,
              orderHistory,
              showStaleInspector,
              false,
              frameTimeNanos,
              hoverNavigation,
              hoverChart);
          if (workspace == Workspace.EXIT_PLAN) {
            PreviewTradingControlsV1.drawExitPlanModal(baselineShell, layout, frameTimeNanos);
          }
          if (isCompanyMigrationWorkspace(workspace)) {
            PreviewCompanyCatalogMigrationV1.draw(
                baselineShell, layout, companyMigrationPreviewState(workspace), frameTimeNanos);
          }
          if (marketRankingPreviewActive(workspace)) {
            drawMarketRankingPreview(baselineShell, layout);
          }
        } finally {
          baselineShell.dispose();
        }
      } finally {
        baselineGraphics.dispose();
      }
      BufferedImage image = downsampleMaster(masterImage, width, height);
      BufferedImage baseline = downsampleMaster(masterBaseline, width, height);
      if (REDESIGN_PREVIEW) {
        image =
            compositeOverCampaignMap(
                image, width, height, layout, insetX, insetY, renderScale, frameTimeNanos);
        baseline =
            compositeOverCampaignMap(
                baseline, width, height, layout, insetX, insetY, renderScale, frameTimeNanos);
      }
      reportPixelEvidence(
          image,
          baseline,
          insetX,
          insetY,
          renderScale,
          layout,
          inspectorBounds,
          width,
          height,
          workspace);
      configure(targetGraphics);
      targetGraphics.drawImage(image, 0, 0, null);
      System.out.println(
          "proportional-logical-layout target="
              + targetWidth
              + "x"
              + targetHeight
              + " canvas="
              + Math.round(TradingWorkstationLayoutV1.BASE_WIDTH)
              + "x"
              + Math.round(TradingWorkstationLayoutV1.BASE_HEIGHT)
              + " scale="
              + String.format(java.util.Locale.ROOT, "%.6f", renderScale)
              + " source=shared-retained-layout");
    } finally {
      graphics.dispose();
    }
  }

  private static BufferedImage compositeOverCampaignMap(
      BufferedImage uiLayer,
      int width,
      int height,
      TradingWorkstationLayoutV1 layout,
      int insetX,
      int insetY,
      float renderScale,
      long frameTimeNanos) {
    BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = result.createGraphics();
    try {
      configure(graphics);
      Graphics2D scene = (Graphics2D) graphics.create();
      try {
        scene.translate(insetX, insetY);
        scene.scale(renderScale, renderScale);
        PreviewCampaignBackdropV1.draw(scene, layout, frameTimeNanos);
      } finally {
        scene.dispose();
      }
      graphics.drawImage(uiLayer, 0, 0, null);
    } finally {
      graphics.dispose();
    }
    return result;
  }

  private static void renderShell(
      Graphics2D graphics,
      TradingWorkstationLayoutV1 layout,
      TradingWorkstationLayoutV1.Bounds inspectorBounds,
      Workspace workspace,
      boolean grouped,
      boolean inspectorVisible,
      boolean orderHistory,
      boolean showStaleInspector,
      boolean decorations,
      long frameTimeNanos,
      boolean hoverNavigation,
      boolean hoverChart) {
    // Java2D 只适配生产 OpenGL 的壳体后端；所有页面内容、按钮、文字和命中仍由生产 retained View 绘制。
    PreviewWorkstationChromeAdapterV1.fillWindowBackground(graphics, layout);
    TradingWorkstationLayoutV1.Bounds header = layout.header();
    PreviewWorkstationChromeAdapterV1.armorPanel(
        graphics,
        header.x() + 1f,
        header.y() + 1f,
        Math.max(1f, header.width() - 2f),
        Math.max(1f, header.height() - 2f),
        PreviewWorkstationChromeAdapterV1.CARD_ALT,
        PreviewWorkstationChromeAdapterV1.LINE);
    if (layout.marketWatch().width() > 0f) {
      drawChromePanel(graphics, layout.marketWatch(), PreviewWorkstationChromeAdapterV1.CARD);
    }
    drawChromePanel(graphics, layout.quote(), PreviewWorkstationChromeAdapterV1.CARD_ALT);
    // 图表底色使用生产 TradingWorkstationPaletteV1.CHART，而不是内容面板色，保证深浅主题一致。
    drawChromePanel(graphics, layout.chart(), PreviewWorkstationChromeAdapterV1.CHART);
    if (decorations && hoverChart) {
      PreviewWorkstationChromeAdapterV1.drawHoverAccents(graphics, layout.chart());
    }

    drawHeader(graphics, layout, workspace, inspectorVisible, frameTimeNanos, hoverNavigation);
    if (workspace == Workspace.TRADING
        || workspace == Workspace.INPUT
        || workspace == Workspace.MARKETS) {
      PreviewMarketRailV1.draw(
          graphics, layout.marketWatch(), grouped, workspace == Workspace.MARKETS, frameTimeNanos);
    } else if (isCompanyWorkspace(workspace)) {
      // 公司左栏无论普通预览还是重做版预览都只使用生产 CompanyRailViewV1 的适配入口；
      // 搜索框、常驻筛选条、浮窗锚定与行高由同一 retained 树决定。
      PreviewCompanyRailV1.draw(
          graphics, layout.marketWatch(), workspace == Workspace.COMPANY_CANDIDATE, frameTimeNanos);
    }
    if (workspace == Workspace.TRADING || workspace == Workspace.INPUT) {
      PreviewContextHeaderV1.draw(
          graphics,
          layout.quote(),
          PreviewContextHeaderV1.contentFor(workspace.name(), false),
          frameTimeNanos);
      PreviewPriceChartV1.draw(graphics, layout.chart(), frameTimeNanos);
      if (inspectorVisible && inspectorBounds != null) {
        drawChromePanel(graphics, inspectorBounds, PreviewWorkstationChromeAdapterV1.CARD_ALT);
        if (showStaleInspector) {
          PreviewReadOnlyDataV1.drawStaleInspector(graphics, inspectorBounds);
        } else {
          PreviewTradingControlsV1.drawTicket(graphics, inspectorBounds, frameTimeNanos);
        }
      }
      if (workspace == Workspace.INPUT) {
        PreviewTradingControlsV1.drawNumericInputModal(graphics, layout, frameTimeNanos);
      }
    } else {
      ContextHeaderContentV1 secondaryHeader =
          workspace == Workspace.ACCOUNT && previewAccountCalendarActive()
              ? AccountFixtureContentV1.calendarHeader(
                  previewAccountCalendarYear(), previewAccountCalendarPercent())
              : PreviewContextHeaderV1.contentFor(workspace.name(), orderHistory);
      PreviewContextHeaderV1.draw(graphics, layout.quote(), secondaryHeader, frameTimeNanos);
      drawSecondaryMain(
          graphics, workspace, layout.chart(), inspectorBounds, orderHistory, frameTimeNanos);
      if (inspectorVisible && inspectorBounds != null) {
        drawChromePanel(graphics, inspectorBounds, PreviewWorkstationChromeAdapterV1.CARD_ALT);
        drawSecondaryTicket(graphics, workspace, inspectorBounds, orderHistory, frameTimeNanos);
      }
    }
  }

  /** 面板背景仅由统一壳体适配器绘制，避免各页面重复维护圆角和边框。 */
  private static void drawChromePanel(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, Color fill) {
    PreviewWorkstationChromeAdapterV1.panel(
        graphics, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill);
  }

  private static void reportPixelEvidence(
      BufferedImage image,
      BufferedImage baseline,
      int insetX,
      int insetY,
      float renderScale,
      TradingWorkstationLayoutV1 layout,
      TradingWorkstationLayoutV1.Bounds inspectorBounds,
      int width,
      int height,
      Workspace workspace) {
    TradingWorkstationLayoutV1.Bounds sample =
        layout.marketWatch().width() > 0f ? layout.marketWatch() : layout.quote();
    int gapX = insetX + Math.round(Math.max(1f, sample.x() + 3f) * renderScale);
    int gapY = insetY + Math.round(sample.y() * renderScale + sample.height() * renderScale * 0.5f);
    int panelX = insetX + Math.round((sample.x() + sample.width() * 0.5f) * renderScale);
    int panelY = insetY + Math.round((sample.y() + sample.height() * 0.5f) * renderScale);
    int modalPanelX = insetX + Math.round(layout.header().width() * renderScale * 0.5f);
    int modalPanelY = insetY + Math.round(layout.windowHeight() * renderScale * 0.5f);
    int outsideX = Math.max(0, insetX / 2);
    int outsideY = Math.max(0, insetY / 2);
    int shellWidth = Math.round(layout.header().width() * renderScale);
    int shellHeight = Math.round(layout.windowHeight() * renderScale);
    int shellPixels =
        countDifferentPixels(
            image,
            baseline,
            insetX + 1,
            insetY + 1,
            Math.max(0, shellWidth - 2),
            Math.max(0, shellHeight - 2));
    int interiorInset = Math.round(TradingWorkstationChromeV1.OUTER_RADIUS * 0.9f * renderScale);
    int interiorPixels =
        countDifferentPixels(
            image,
            baseline,
            insetX + interiorInset,
            insetY + interiorInset,
            Math.max(0, shellWidth - interiorInset * 2),
            Math.max(0, shellHeight - interiorInset * 2));
    int padding = safePanelPadding();
    int safeHeaderPixels =
        countSafePanelDecorationPixels(
            image,
            baseline,
            insetX,
            insetY,
            renderScale,
            layout.header(),
            inspectorBounds,
            padding);
    int safeMarketPixels =
        countSafePanelDecorationPixels(
            image,
            baseline,
            insetX,
            insetY,
            renderScale,
            layout.marketWatch(),
            inspectorBounds,
            padding);
    int safeQuotePixels =
        countSafePanelDecorationPixels(
            image, baseline, insetX, insetY, renderScale, layout.quote(), inspectorBounds, padding);
    int safeChartPixels =
        countSafePanelDecorationPixels(
            image, baseline, insetX, insetY, renderScale, layout.chart(), inspectorBounds, padding);
    int safeTicketPixels =
        countSafePanelDecorationPixels(
            image,
            baseline,
            insetX,
            insetY,
            renderScale,
            layout.ticket(),
            inspectorBounds,
            padding);
    int safeInspectorPixels =
        inspectorBounds == null
            ? 0
            : countSafePanelDecorationPixels(
                image, baseline, insetX, insetY, renderScale, inspectorBounds, null, padding);
    int safePanelDecorationPixels =
        safeHeaderPixels
            + safeMarketPixels
            + safeQuotePixels
            + safeChartPixels
            + safeTicketPixels
            + safeInspectorPixels;
    // 0.10.5 已按用户要求删除整层假流光、玻璃色调和边缘滤镜；默认场景的壳体与基线完全相同，
    // shellPixels=0 是正确结果，不再用“必须存在动态装饰”的旧门禁反向强迫实现伪光影。
    // 若将来增加可选 hover 证据，应只在对应预览属性显式启用时检查差异，不能让普通页面失败。
    // 重做版面板不透明，外层装饰只允许出现在窗口外框；若进入面板内部即判定为泄漏。
    if (REDESIGN_PREVIEW
        && workspace != Workspace.INPUT
        && workspace != Workspace.EXIT_PLAN
        && !isCompanyMigrationWorkspace(workspace)
        && width >= 1366
        && interiorPixels != 0) {
      throw new IllegalStateException(
          "opaque redesign panels leaked outer chrome into interior at "
              + width
              + "x"
              + height
              + " workspace="
              + workspace.id
              + " changedPixels="
              + interiorPixels
              + " first="
              + firstDifferentPixelInRect(
                  image,
                  baseline,
                  insetX + interiorInset,
                  insetY + interiorInset,
                  Math.max(0, shellWidth - interiorInset * 2),
                  Math.max(0, shellHeight - interiorInset * 2)));
    }
    if (!REDESIGN_PREVIEW
        && workspace != Workspace.INPUT
        && workspace != Workspace.EXIT_PLAN
        && !isCompanyMigrationWorkspace(workspace)
        && width >= 1366
        && interiorPixels <= 0) {
      throw new IllegalStateException(
          "chrome generated no supported interior decoration pixels at "
              + width
              + "x"
              + height
              + " workspace="
              + workspace.id);
    }
    if (safePanelDecorationPixels != 0) {
      System.out.println(
          "safe-diff header="
              + firstDifferentPixel(
                  image, baseline, insetX, insetY, renderScale, layout.header(), padding)
              + " market="
              + firstDifferentPixel(
                  image, baseline, insetX, insetY, renderScale, layout.marketWatch(), padding)
              + " quote="
              + firstDifferentPixel(
                  image, baseline, insetX, insetY, renderScale, layout.quote(), padding)
              + " chart="
              + firstDifferentPixel(
                  image, baseline, insetX, insetY, renderScale, layout.chart(), padding)
              + " inspector="
              + (inspectorBounds == null
                  ? "none"
                  : firstDifferentPixel(
                      image, baseline, insetX, insetY, renderScale, inspectorBounds, padding)));
      throw new IllegalStateException(
          "chrome entered panel content safe areas at "
              + width
              + "x"
              + height
              + " workspace="
              + workspace.id
              + " changedPixels="
              + safePanelDecorationPixels
              + " header="
              + safeHeaderPixels
              + " market="
              + safeMarketPixels
              + " quote="
              + safeQuotePixels
              + " chart="
              + safeChartPixels
              + " ticket="
              + safeTicketPixels
              + " inspector="
              + safeInspectorPixels);
    }
    System.out.println(
        "pixel-evidence outside="
            + colorAt(image, outsideX, outsideY)
            + " shellGap="
            + colorAt(image, gapX, gapY)
            + " dataPanel="
            + colorAt(image, panelX, panelY)
            + " shellPixels="
            + shellPixels
            + " interiorPixels="
            + interiorPixels
            + " safePanelPixels="
            + safePanelDecorationPixels
            + (workspace == Workspace.INPUT || isCompanyMigrationWorkspace(workspace)
                ? " modalPanel=" + colorAt(image, modalPanelX, modalPanelY)
                : "")
            + " viewport="
            + width
            + "x"
            + height
            + " workspace="
            + workspace.id);
  }

  private static boolean isCompanyMigrationWorkspace(Workspace workspace) {
    return workspace == Workspace.COMPANY_MIGRATION
        || workspace == Workspace.COMPANY_MIGRATION_BLOCKED
        || workspace == Workspace.COMPANY_MIGRATION_FAILED;
  }

  /** 仅行情工作区可通过预览属性调出生产排行 Modal，用于固定离线证据。 */
  private static boolean marketRankingPreviewActive(Workspace workspace) {
    return workspace == Workspace.MARKETS
        && !System.getProperty("sxb.preview.marketRanking", "").trim().isEmpty();
  }

  /** 排行浮层直接复用当前行情内容与生产面板，不在预览侧重画表头、行高或遮罩。 */
  private static void drawMarketRankingPreview(
      Graphics2D shell, TradingWorkstationLayoutV1 layout) {
    MarketScreenerContentV1 content =
        PreviewMarketScreenerV1.marketContent(
            Math.round(TradingWorkstationLayoutV1.BASE_WIDTH),
            Math.round(TradingWorkstationLayoutV1.BASE_HEIGHT));
    PreviewMarketScreenerV1.drawRankingOverlay(
        shell, layout.header().width(), layout.windowHeight(), content);
  }

  private static PreviewCompanyCatalogMigrationV1.State companyMigrationPreviewState(
      Workspace workspace) {
    if (workspace == Workspace.COMPANY_MIGRATION_BLOCKED) {
      return PreviewCompanyCatalogMigrationV1.State.BLOCKED;
    }
    if (workspace == Workspace.COMPANY_MIGRATION_FAILED) {
      return PreviewCompanyCatalogMigrationV1.State.FAILED;
    }
    return PreviewCompanyCatalogMigrationV1.State.READY;
  }

  private static int safePanelPadding() {
    int padding =
        Math.max(
            12,
            (int)
                    Math.ceil(
                        TradingWorkstationChromeV1.PANEL_INNER_RAIL_INSET
                            + TradingWorkstationChromeV1.PANEL_INNER_RAIL_TOLERANCE)
                + 1);
    return padding;
  }

  private static int countSafePanelDecorationPixels(
      BufferedImage image,
      BufferedImage baseline,
      int insetX,
      int insetY,
      float renderScale,
      TradingWorkstationLayoutV1.Bounds bounds,
      TradingWorkstationLayoutV1.Bounds overlay,
      int padding) {
    if (overlay != null && intersects(bounds, overlay)) {
      return 0;
    }
    int scaledPadding = Math.max(1, Math.round(padding * renderScale));
    int left = insetX + Math.round(bounds.x() * renderScale);
    int top = insetY + Math.round(bounds.y() * renderScale);
    int width = Math.round(bounds.width() * renderScale);
    int height = Math.round(bounds.height() * renderScale);
    if (width <= scaledPadding * 2 || height <= scaledPadding * 2) {
      return 0;
    }
    return countDifferentPixelsStrong(
        image,
        baseline,
        left + scaledPadding,
        top + scaledPadding,
        width - scaledPadding * 2,
        height - scaledPadding * 2);
  }

  private static boolean intersects(
      TradingWorkstationLayoutV1.Bounds left, TradingWorkstationLayoutV1.Bounds right) {
    return left.x() < right.right()
        && left.right() > right.x()
        && left.y() < right.bottom()
        && left.bottom() > right.y();
  }

  private static String firstDifferentPixel(
      BufferedImage image,
      BufferedImage baseline,
      int insetX,
      int insetY,
      float renderScale,
      TradingWorkstationLayoutV1.Bounds bounds,
      int padding) {
    int scaledPadding = Math.max(1, Math.round(padding * renderScale));
    int startX = insetX + Math.round(bounds.x() * renderScale) + scaledPadding;
    int startY = insetY + Math.round(bounds.y() * renderScale) + scaledPadding;
    int maxX = insetX + Math.round(bounds.right() * renderScale) - scaledPadding;
    int maxY = insetY + Math.round(bounds.bottom() * renderScale) - scaledPadding;
    for (int y = Math.max(0, startY); y < Math.min(image.getHeight(), maxY); y++) {
      for (int x = Math.max(0, startX); x < Math.min(image.getWidth(), maxX); x++) {
        if (pixelDiffersStrong(image.getRGB(x, y), baseline.getRGB(x, y))) {
          return x
              + ","
              + y
              + ":"
              + Integer.toHexString(baseline.getRGB(x, y))
              + "->"
              + Integer.toHexString(image.getRGB(x, y));
        }
      }
    }
    return "none";
  }

  private static int countDifferentPixels(
      BufferedImage image, BufferedImage baseline, int startX, int startY, int width, int height) {
    int count = 0;
    int minX = Math.max(0, startX);
    int minY = Math.max(0, startY);
    int maxX = Math.min(image.getWidth(), startX + width);
    int maxY = Math.min(image.getHeight(), startY + height);
    for (int y = minY; y < maxY; y++) {
      for (int x = minX; x < maxX; x++) {
        if (pixelDiffers(image.getRGB(x, y), baseline.getRGB(x, y))) {
          count++;
        }
      }
    }
    return count;
  }

  private static String firstDifferentPixelInRect(
      BufferedImage image, BufferedImage baseline, int startX, int startY, int width, int height) {
    int minX = Math.max(0, startX);
    int minY = Math.max(0, startY);
    int maxX = Math.min(image.getWidth(), startX + width);
    int maxY = Math.min(image.getHeight(), startY + height);
    for (int y = minY; y < maxY; y++) {
      for (int x = minX; x < maxX; x++) {
        if (pixelDiffers(image.getRGB(x, y), baseline.getRGB(x, y))) {
          return x
              + ","
              + y
              + ":"
              + Integer.toHexString(baseline.getRGB(x, y))
              + "->"
              + Integer.toHexString(image.getRGB(x, y));
        }
      }
    }
    return "none";
  }

  private static int countDifferentPixelsStrong(
      BufferedImage image, BufferedImage baseline, int startX, int startY, int width, int height) {
    int count = 0;
    int minX = Math.max(0, startX);
    int minY = Math.max(0, startY);
    int maxX = Math.min(image.getWidth(), startX + width);
    int maxY = Math.min(image.getHeight(), startY + height);
    for (int y = minY; y < maxY; y++) {
      for (int x = minX; x < maxX; x++) {
        if (pixelDiffersStrong(image.getRGB(x, y), baseline.getRGB(x, y))) {
          count++;
        }
      }
    }
    return count;
  }

  private static boolean pixelDiffers(int left, int right) {
    return channelDifference(left >>> 24, right >>> 24) > 1
        || channelDifference(left >>> 16, right >>> 16) > 1
        || channelDifference(left >>> 8, right >>> 8) > 1
        || channelDifference(left, right) > 1;
  }

  private static boolean pixelDiffersStrong(int left, int right) {
    return channelDifference(left >>> 24, right >>> 24) > 4
        || channelDifference(left >>> 16, right >>> 16) > 4
        || channelDifference(left >>> 8, right >>> 8) > 4
        || channelDifference(left, right) > 4;
  }

  private static int channelDifference(int left, int right) {
    return Math.abs((left & 0xFF) - (right & 0xFF));
  }

  private static String colorAt(BufferedImage image, int x, int y) {
    return String.format("#%08X", Integer.valueOf(image.getRGB(x, y)));
  }

  private static void drawHeader(
      Graphics2D graphics,
      TradingWorkstationLayoutV1 layout,
      Workspace workspace,
      boolean inspectorVisible,
      long frameTimeNanos,
      boolean hoverNavigation) {
    // 预览与运行时必须共用同一个 retained Header 树；禁止在这里维护第二套手绘命令栏，
    // 否则页签间距、未来入口、时间/资金四列和英文省略都会与实机漂移。
    TradingWorkstationLayoutV1.Bounds header = layout.header();
    WorkspaceId selected = previewWorkspaceId(workspace);
    List<TradingNavigationViewV1.Item> primaryItems = new java.util.ArrayList<>();
    WorkspaceId[] order = {
      WorkspaceId.INSTRUMENT,
      WorkspaceId.MARKETS,
      WorkspaceId.ORDERS,
      WorkspaceId.ACCOUNT,
      WorkspaceId.COMPANY_RESEARCH
    };
    String[] labels = {
      PreviewCopyV1.t("交易"),
      PreviewCopyV1.t("行情"),
      PreviewCopyV1.t("订单"),
      PreviewCopyV1.t("账户"),
      PreviewCopyV1.english() ? "Firms" : "公司"
    };
    for (int index = 0; index < order.length; index++) {
      WorkspaceId item = order[index];
      primaryItems.add(
          new TradingNavigationViewV1.Item(
              item.id(),
              labels[index],
              true,
              workspace != Workspace.PORTHOLE && item == selected,
              () -> previewNoOp()));
    }
    // Navigation 的构造槽位名是历史命名；生产 Presenter 依次放入舷窗、交易总监和指数。
    // 顺序必须与生产 workstationHeaderNavigation() 保持一致，不能把舷窗误塞进主导航列表。
    TradingNavigationViewV1.Item porthole =
        new TradingNavigationViewV1.Item(
            WorkspaceId.PORTHOLE.id(),
            PreviewCopyV1.t("舷窗"),
            true,
            workspace == Workspace.PORTHOLE,
            () -> previewNoOp());
    TradingNavigationViewV1.Item tradeDirector =
        new TradingNavigationViewV1.Item(
            "trade-director", PreviewCopyV1.t("交易总监"), false, false, () -> previewNoOp());
    TradingNavigationViewV1.Item index =
        new TradingNavigationViewV1.Item(
            "index", PreviewCopyV1.t("指数"), false, false, () -> previewNoOp());
    List<SectorBreadthTableViewV1.EntryV1> sectorEntries =
        Arrays.asList(
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("农业"), "+0.06%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("水产"), "-0.12%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("采矿"), "+0.70%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("精炼"), "+0.20%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("能源加工"), "+0.31%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("重工业"), "-0.44%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("消费品"), "+0.18%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
            new SectorBreadthTableViewV1.EntryV1(
                PreviewCopyV1.t("服务"), "-0.03%", SectorBreadthTableViewV1.ToneV1.NEGATIVE));
    TradingWorkstationHeaderViewV1.Content content =
        new TradingWorkstationHeaderViewV1.Content(
            PreviewCopyV1.t("3月 26日, 206"),
            "12:21",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("净资产"), "1.24M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.english() ? "Cash" : "现金余额", "824.20K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.english() ? "Debt" : "总负债", "428.60K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("可用保证金"), "612.40K cr")),
            PreviewCopyV1.english() ? "Close [ESC]" : "关闭 [ESC]",
            () -> previewNoOp(),
            new TradingWorkstationHeaderViewV1.Navigation(
                primaryItems, porthole, tradeDirector, index, sectorEntries));
    TradingWorkstationHeaderViewV1 view =
        new TradingWorkstationHeaderViewV1(
            Math.max(1, Math.round(header.width())),
            Math.max(1, Math.round(header.height())),
            content);
    if (hoverNavigation) {
      view.setHoveredSlot(TradingWorkstationHeaderLayoutV1.SlotV1.NAVIGATION);
    }
    UiRoot root = new UiRoot(view);
    for (Button button : view.navigationView().buttons()) {
      root.registerFocusTarget(button);
    }
    if (view.portholeButton() != null) {
      root.registerFocusTarget(view.portholeButton());
    }
    root.registerFocusTarget(view.closeButton());
    Graphics2D headerGraphics = (Graphics2D) graphics.create();
    try {
      headerGraphics.translate(Math.round(header.x()), Math.round(header.y()));
      Java2DUiRenderContext context = new Java2DUiRenderContext(headerGraphics, frameTimeNanos);
      root.layout(
          UiRect.viewport(Math.max(1f, header.width()), Math.max(1f, header.height())), context);
      root.paint(context);
    } finally {
      headerGraphics.dispose();
    }
  }

  /**
   * 把预览属性映射到运行时账户活动枚举。
   *
   * <p>非法值直接失败，不悄悄回退到账本页；这样场景注册表、截图和测试才能及时发现拼写漂移。
   */
  private static AccountActivityModeV1 previewAccountActivityMode() {
    String requested = System.getProperty("sxb.preview.accountTab", "ledger").trim();
    if ("calendar".equalsIgnoreCase(requested)) {
      requested = "ledger";
    }
    AccountActivityModeV1 mode = AccountActivityModeV1.fromId(requested);
    if (mode == null) {
      throw new IllegalArgumentException("unknown account preview tab: " + requested);
    }
    return mode;
  }

  private static boolean previewAccountCalendarActive() {
    return !previewAccountCalendarScope().isEmpty();
  }

  private static boolean previewAccountCalendarYear() {
    return "year".equals(previewAccountCalendarScope());
  }

  private static String previewAccountCalendarScope() {
    String value =
        System.getProperty("sxb.preview.accountCalendar", "")
            .trim()
            .toLowerCase(java.util.Locale.ROOT);
    if (value.isEmpty() || "month".equals(value) || "year".equals(value)) {
      return value;
    }
    throw new IllegalArgumentException("unknown account calendar scope: " + value);
  }

  private static boolean previewAccountCalendarPercent() {
    String value =
        System.getProperty("sxb.preview.calendarMetric", "amount")
            .trim()
            .toLowerCase(java.util.Locale.ROOT);
    if ("amount".equals(value)) {
      return false;
    }
    if ("percent".equals(value)) {
      return true;
    }
    throw new IllegalArgumentException("unknown account calendar metric: " + value);
  }

  private static WorkspaceId previewWorkspaceId(Workspace workspace) {
    if (workspace == Workspace.TRADING || workspace == Workspace.INPUT) {
      return WorkspaceId.INSTRUMENT;
    }
    if (workspace == Workspace.MARKETS) {
      return WorkspaceId.MARKETS;
    }
    if (workspace == Workspace.ORDERS) {
      return WorkspaceId.ORDERS;
    }
    if (workspace == Workspace.ACCOUNT) {
      return WorkspaceId.ACCOUNT;
    }
    if (workspace == Workspace.PORTHOLE) {
      return WorkspaceId.DIAGNOSTICS;
    }
    if (isCompanyWorkspace(workspace)) {
      return WorkspaceId.COMPANY_RESEARCH;
    }
    return WorkspaceId.DIAGNOSTICS;
  }

  private static void drawSecondaryMain(
      Graphics2D graphics,
      Workspace workspace,
      TradingWorkstationLayoutV1.Bounds area,
      TradingWorkstationLayoutV1.Bounds inspectorBounds,
      boolean orderHistory,
      long frameTimeNanos) {
    Graphics2D clipped = clipped(graphics, area);
    try {
      float contentRight =
          inspectorBounds != null && inspectorBounds.x() < area.right()
              ? inspectorBounds.x() - TradingWorkstationLayoutV1.GUTTER
              : area.right();
      if (isCompanyWorkspace(workspace)) {
        // 公司正文固定复用生产 CompanyResearchViewV1，即使场景由 redesigned shell 生成也只替换
        // 外壳配色，不再保留与实机不同的公司卡片、栏目或新闻排布。
        drawCompanyResearchView(
            clipped,
            area,
            Math.max(1f, contentRight - area.x()),
            workspace == Workspace.COMPANY_CANDIDATE,
            frameTimeNanos);
        return;
      }
      switch (workspace) {
        case MARKETS:
          PreviewMarketScreenerV1.drawMain(
              clipped, area.x(), area.y(), Math.max(1f, contentRight - area.x()), area.height());
          return;
        case ORDERS:
          drawOrdersDashboard(
              clipped, area, Math.max(1f, contentRight - area.x()), orderHistory, frameTimeNanos);
          return;
        case ACCOUNT:
          if (previewAccountCalendarActive()) {
            PreviewReadOnlyDataV1.drawAccountCalendar(
                clipped,
                area.x(),
                area.y(),
                Math.max(1f, contentRight - area.x()),
                area.height(),
                previewAccountCalendarYear(),
                previewAccountCalendarPercent(),
                frameTimeNanos);
          } else {
            // 账户页使用与生产相同的仪表盘 retained 视图；活动页签由同一内容模型切换。
            PreviewReadOnlyDataV1.drawAccountDashboard(
                clipped,
                area.x(),
                area.y(),
                Math.max(1f, contentRight - area.x()),
                area.height(),
                previewAccountActivityMode(),
                frameTimeNanos);
          }
          return;
        case DIAGNOSTICS:
          PreviewReadOnlyDataV1.draw(
              clipped,
              area.x(),
              area.y(),
              Math.max(1f, contentRight - area.x()),
              area.height(),
              PreviewReadOnlyDataV1.diagnosticsContent(),
              true,
              frameTimeNanos);
          return;
        case PORTHOLE:
          // 观景台使用生产 PortholeDeckViewV1 + 同一套右侧控制卡与状态条；离线层只在
          // 测量出的透明大开口内绘制模拟星图，右侧控件和命中边界没有第二套实现。
          PreviewPortholeDeckV1.draw(clipped, area, frameTimeNanos);
          return;
        default:
          throw new IllegalArgumentException("workspace has no secondary main: " + workspace.id);
      }
    } finally {
      clipped.dispose();
    }
  }

  private static void drawCompanyResearchView(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds area,
      float width,
      boolean candidate,
      long animationTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(area.height()));
    CompanyResearchContentV1 content =
        CompanyResearchFixtureContentV1.content(
            COMPANY_RESEARCH_SECTION, candidate, viewHeight, PreviewCopyV1::t);
    CompanyResearchViewV1 view =
        new CompanyResearchViewV1(viewWidth, viewHeight, content, index -> previewNoOp());
    UiRoot root = new UiRoot(view);
    Graphics2D companyGraphics = (Graphics2D) graphics.create();
    try {
      companyGraphics.translate(Math.round(area.x()), Math.round(area.y()));
      companyGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context =
          new Java2DUiRenderContext(companyGraphics, animationTimeNanos);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      if (COMPANY_NEWS_DETAIL) {
        CompanyResearchContentV1.NewsCardV1 detail = view.findNewsCard("q1").orElse(null);
        if (detail != null) {
          int panelWidth = CompanyNewsDetailOverlayV1.widthFor(viewWidth);
          int panelHeight = CompanyNewsDetailOverlayV1.heightFor(viewHeight);
          CompanyNewsDetailOverlayV1 overlay =
              new CompanyNewsDetailOverlayV1(
                  panelWidth,
                  panelHeight,
                  detail,
                  PreviewCopyV1.t("关闭"),
                  TradingWorkstationPreview::previewNoOp);
          root.openLayer(
              UiLayerKindV1.MODAL,
              overlay,
              UiRect.hostBounds(
                  (viewWidth - panelWidth) * 0.5f,
                  (viewHeight - panelHeight) * 0.5f,
                  panelWidth,
                  panelHeight),
              null);
          for (UiNode target : overlay.focusTargets()) {
            root.registerFocusTarget(target);
          }
          // openLayer 的首次布局使用后备文本度量；预览随后用 Java2D 上下文重排，
          // 才能与生产宿主拿到同样的文本边界证据。
          root.layout(UiRect.viewport(viewWidth, viewHeight), context);
        }
      }
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(
          companyGraphics, view.portholeBounds(), animationTimeNanos);
    } finally {
      companyGraphics.dispose();
    }
  }

  private static String t(String value) {
    return PreviewCopyV1.t(value);
  }

  /**
   * 使用生产 OrdersDashboardViewV1 绘制订单主页，并在 retained 树之后清理舷窗开口。
   *
   * <p>样本只设置预览悬停订单 ID；组件结构、卡片滚动、指标与分批面板均由生产 View 构造。
   */
  private static void drawOrdersDashboard(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds area,
      float width,
      boolean history,
      long frameTimeNanos) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(area.height()));
    OrdersDashboardViewV1 view =
        new OrdersDashboardViewV1(viewWidth, viewHeight, OrdersFixtureContentV1.dashboard(history));
    if (!history) {
      view.setPreviewHoveredCardId("preview-order-0");
    }
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(area.x()), Math.round(area.y()));
      viewGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, frameTimeNanos);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      root.paint(context);
      for (UiRect hole : view.portholeBoundsList()) {
        PreviewReadOnlyDataV1.paintPorthole(viewGraphics, hole, frameTimeNanos);
      }
    } finally {
      viewGraphics.dispose();
    }
  }

  /** 订单检查器预览直接实例化生产 OrdersInspectorViewV1。 */
  private static void drawOrdersInspector(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket, boolean history) {
    int viewWidth = Math.max(1, Math.round(ticket.width()));
    int viewHeight = Math.max(1, Math.round(ticket.height()));
    OrdersInspectorViewV1 view =
        new OrdersInspectorViewV1(viewWidth, viewHeight, OrdersFixtureContentV1.inspector(history));
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(ticket.x()), Math.round(ticket.y()));
      viewGraphics.clipRect(0, 0, viewWidth, viewHeight);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, 0L);
      root.layout(UiRect.viewport(viewWidth, viewHeight), context);
      root.paint(context);
    } finally {
      viewGraphics.dispose();
    }
  }

  private static void previewNoOp() {
    return;
  }

  private static void drawSecondaryTicket(
      Graphics2D graphics,
      Workspace workspace,
      TradingWorkstationLayoutV1.Bounds ticket,
      boolean orderHistory,
      long animationTimeNanos) {
    if (workspace == Workspace.ORDERS) {
      drawOrdersInspector(graphics, ticket, orderHistory);
      return;
    }
    if (workspace == Workspace.ACCOUNT) {
      if (previewAccountCalendarActive()) {
        PreviewTradingControlsV1.drawAccountInspector(
            graphics,
            ticket,
            true,
            previewAccountCalendarYear(),
            previewAccountCalendarPercent(),
            animationTimeNanos);
      } else {
        PreviewTradingControlsV1.drawWalletTicket(graphics, ticket, animationTimeNanos);
      }
      return;
    }
    if (workspace == Workspace.MARKETS) {
      PreviewReadOnlyDataV1.draw(
          graphics,
          ticket.x(),
          ticket.y(),
          ticket.width(),
          ticket.height(),
          PreviewMarketScreenerV1.inspectorContent(),
          false,
          "market",
          animationTimeNanos);
      return;
    }
    if (workspace == Workspace.COMPANY || workspace == Workspace.COMPANY_CANDIDATE) {
      PreviewSecondarySidePanelsV1.drawCompany(
          graphics,
          ticket,
          workspace == Workspace.COMPANY_CANDIDATE,
          COMPANY_RESEARCH_SECTION == CompanyResearchSectionV1.NEWS,
          animationTimeNanos);
      return;
    }
    if (workspace == Workspace.DIAGNOSTICS) {
      PreviewSecondarySidePanelsV1.drawDiagnostics(graphics, ticket, animationTimeNanos);
      return;
    }
    throw new IllegalArgumentException("workspace has no secondary ticket: " + workspace.id);
  }

  private static Graphics2D clipped(Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds) {
    Graphics2D clipped = (Graphics2D) graphics.create();
    clipped.clipRect(
        (int) bounds.x(),
        (int) bounds.y(),
        (int) Math.ceil(bounds.width()),
        (int) Math.ceil(bounds.height()));
    return clipped;
  }

  private static boolean isCompanyWorkspace(Workspace workspace) {
    return workspace == Workspace.COMPANY || workspace == Workspace.COMPANY_CANDIDATE;
  }

  private static void configureDirectionColors() {
    String themeValue = System.getProperty("sxb.preview.themeMode", "light");
    org.sectorbourse.ui.TerminalThemeModeV1 themeMode =
        org.sectorbourse.ui.TerminalThemeModeV1.fromValue(themeValue)
            .orElseThrow(
                () -> new IllegalArgumentException("unknown preview theme mode: " + themeValue));
    UiTheme.activateThemeMode(themeMode);
    // 未显式传预览覆盖值时交给 AUTO：中英文预览分别走区域默认，显式值仍模拟 LunaLib 覆盖。
    UiTheme.activateDirectionConvention(
        PreviewPriceDirectionColorConventionV1.fromSetting(
            System.getProperty("sxb.preview.directionColorConvention", "auto")),
        System.getProperty("sxb.preview.locale", "zh-CN"));
  }
}
