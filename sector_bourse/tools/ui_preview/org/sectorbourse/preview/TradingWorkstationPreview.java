/*
 * 职责：使用与产品相同的 TradingWorkstationLayoutV1 和配色，离屏渲染交易工作台 PNG。
 * 边界：只用于视觉预检，不执行交易、不加载 Starsector、不替代游戏内 TooltipMaker/GL 实机门禁；
 * 默认固定动画时间桶，品牌相位和 hover 证据可按属性重复生成。
 * 失败语义：参数非法或输出目录不可写时以非零退出；成功时输出绝对路径和视口尺寸。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.imageio.ImageIO;
import org.sectorbourse.adapters.starsector.ui.framework.AccountFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyNewsDetailOverlayV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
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
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationContrastV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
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

  private static Color HEADER;
  private static Color NAV;
  private static Color PANEL;
  private static Color PANEL_ALT;
  private static Color CHART;
  private static Color EDGE;
  private static Color GRID;
  private static Color TEXT;
  private static Color MUTED;
  private static Color ACCENT;
  private static Color INFO;
  private static Color WARM;

  static {
    refreshPreviewThemeColors();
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
    fillWindowBackground(graphics, layout, decorations, frameTimeNanos);
    if (REDESIGN_PREVIEW) {
      // 生产 HeaderView 负责所有内部卡片、凹槽、文字和切角按钮；预览壳层只补外圈复合装甲，
      // 与实机 drawHeaderSegments 承担相同职责，不再手绘时间/账户/关闭小卡片。
      TradingWorkstationLayoutV1.Bounds header = layout.header();
      PreviewRedesignPrimitivesV1.armorPanel(
          graphics,
          header.x() + 1f,
          header.y() + 1f,
          Math.max(1f, header.width() - 2f),
          Math.max(1f, header.height() - 2f),
          PreviewRedesignPrimitivesV1.CARD_ALT,
          PreviewRedesignPrimitivesV1.LINE);
    } else {
      drawHeaderPanelFills(graphics, layout.header(), hoverNavigation);
    }
    if (layout.marketWatch().width() > 0f) {
      if (REDESIGN_PREVIEW) {
        fillRoundedPanelSolid(
            graphics,
            PreviewRedesignPrimitivesV1.CARD,
            layout.marketWatch(),
            1f,
            TradingWorkstationChromeV1.PANEL_RADIUS,
            true,
            frameTimeNanos);
      } else {
        fillRoundedPanel(
            graphics,
            PANEL,
            layout.marketWatch(),
            TradingWorkstationSurfaceV1.MARKET,
            TradingWorkstationChromeV1.PANEL_RADIUS,
            decorations,
            frameTimeNanos);
      }
    }
    if (REDESIGN_PREVIEW) {
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD_ALT,
          layout.quote(),
          1f,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          true,
          frameTimeNanos);
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD,
          layout.chart(),
          1f,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          true,
          frameTimeNanos);
    } else {
      fillRoundedPanel(
          graphics,
          PANEL_ALT,
          layout.quote(),
          TradingWorkstationSurfaceV1.INFO_STRIP,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          decorations,
          frameTimeNanos);
      fillRoundedPanel(
          graphics,
          CHART,
          layout.chart(),
          TradingWorkstationSurfaceV1.CHART,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          decorations,
          frameTimeNanos);
    }
    if (decorations && hoverChart) {
      Graphics2D chrome = (Graphics2D) graphics.create();
      try {
        drawPreviewHoverAccents(chrome, layout.chart());
      } finally {
        chrome.dispose();
      }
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
        if (REDESIGN_PREVIEW) {
          fillRoundedPanelSolid(
              graphics,
              PreviewRedesignPrimitivesV1.CARD_ALT,
              inspectorBounds,
              1f,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              true,
              frameTimeNanos);
        } else {
          fillRoundedPanelSolid(
              graphics,
              PANEL_ALT,
              inspectorBounds,
              layout.ticket().width() <= 0f
                  ? TradingWorkstationSurfaceV1.OVERLAY
                  : TradingWorkstationSurfaceV1.TICKET,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              decorations,
              frameTimeNanos);
        }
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
        if (REDESIGN_PREVIEW) {
          fillRoundedPanelSolid(
              graphics,
              PreviewRedesignPrimitivesV1.CARD_ALT,
              inspectorBounds,
              1f,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              true,
              frameTimeNanos);
        } else {
          fillRoundedPanelSolid(
              graphics,
              PANEL_ALT,
              inspectorBounds,
              layout.ticket().width() <= 0f
                  ? TradingWorkstationSurfaceV1.OVERLAY
                  : TradingWorkstationSurfaceV1.TICKET,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              decorations,
              frameTimeNanos);
        }
        drawSecondaryTicket(graphics, workspace, inspectorBounds, orderHistory, frameTimeNanos);
      }
    }
  }

  /** 重做版使用实心深石墨底壳，白色装甲板之间的结构缝不再透出星图。 */
  private static void fillWindowBackground(
      Graphics2D graphics,
      TradingWorkstationLayoutV1 layout,
      boolean outline,
      long animationTimeNanos) {
    float width = Math.max(1f, layout.header().width());
    float height = Math.max(1f, layout.windowHeight());
    if (REDESIGN_PREVIEW) {
      // 外框描边会改变 Graphics2D 的 stroke；必须在子上下文里绘制，
      // 否则后续内容细线会继承 1.25px 描边，在有无装饰的对照图里产生伪差异。
      Graphics2D shell = (Graphics2D) graphics.create();
      try {
        Path2D.Float chassis =
            spacecraftPanelShape(
                0.5f,
                0.5f,
                width - 1f,
                height - 1f,
                TradingWorkstationChromeV1.SHELL_LARGE_CUT,
                TradingWorkstationChromeV1.SHELL_SMALL_CUT);
        shell.setColor(new Color(TradingWorkstationPaletteV1.SHELL_CHASSIS, true));
        shell.fill(chassis);
        if (outline) {
          // 外壳只在最外沿保留一圈冷光，光晕由两条透明描边组成，不做 framebuffer 模糊。
          shell.setColor(new Color(TradingWorkstationPaletteV1.SHELL_EDGE_GLOW, true));
          shell.setStroke(new BasicStroke(4f));
          shell.draw(chassis);
          shell.setColor(new Color(TradingWorkstationPaletteV1.SHELL_EDGE_LIGHT, true));
          shell.setStroke(new BasicStroke(1.25f));
          shell.draw(chassis);
        }
      } finally {
        shell.dispose();
      }
      return;
    }
    float radius =
        Math.min(TradingWorkstationChromeV1.OUTER_RADIUS, Math.min(width, height) * 0.5f);
    RoundRectangle2D.Float shape =
        new RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, radius * 2f, radius * 2f);
    Graphics2D surface = (Graphics2D) graphics.create();
    try {
      surface.setColor(
          new Color(
              (TradingWorkstationPortholeV1.GLASS_TINT_RGB >> 16) & 0xff,
              (TradingWorkstationPortholeV1.GLASS_TINT_RGB >> 8) & 0xff,
              TradingWorkstationPortholeV1.GLASS_TINT_RGB & 0xff,
              toAlphaByte(TradingWorkstationPortholeV1.glassTintAlpha(animationTimeNanos))));
      surface.fill(shape);
      float whiteAlpha =
          TradingWorkstationPortholeV1.glassWhiteAlpha(animationTimeNanos)
              + TradingWorkstationPortholeV1.glassSheenAlpha(animationTimeNanos);
      surface.setColor(new Color(255, 255, 255, toAlphaByte(whiteAlpha)));
      surface.fill(shape);
      if (outline) {
        surface.setStroke(new BasicStroke(1f));
        surface.setColor(withAlpha(EDGE, 0.34f));
        surface.draw(shape);
      }
    } finally {
      surface.dispose();
    }
  }

  private static int toAlphaByte(float alpha) {
    return Math.max(0, Math.min(255, Math.round(alpha * 255f)));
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
    if (workspace != Workspace.INPUT
        && workspace != Workspace.EXIT_PLAN
        && !isCompanyMigrationWorkspace(workspace)
        && width >= 1366
        && shellPixels <= 0) {
      throw new IllegalStateException(
          "chrome generated no visible decoration pixels at "
              + width
              + "x"
              + height
              + " workspace="
              + workspace.id);
    }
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

  private static void drawHeaderPanelFills(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds header, boolean hoverNavigation) {
    TradingWorkstationHeaderLayoutV1 segments =
        TradingWorkstationHeaderLayoutV1.resolve(header.width(), header.height());
    TradingWorkstationLayoutV1.Bounds navigation = segments.navigation();
    fillRoundedHeaderSegment(
        graphics, NAV, navigation, TradingWorkstationSurfaceV1.HEADER_NAVIGATION);
    fillRoundedHeaderSegment(
        graphics, HEADER, segments.time(), TradingWorkstationSurfaceV1.HEADER_TIME);
    fillRoundedHeaderSegment(
        graphics, HEADER, segments.account(), TradingWorkstationSurfaceV1.HEADER_ACCOUNT);
    fillRoundedHeaderSegment(
        graphics, PANEL_ALT, segments.close(), TradingWorkstationSurfaceV1.HEADER_CLOSE);
    strokeGlassRim(graphics, navigation, TradingWorkstationChromeV1.HEADER_RADIUS, 1f, 0.82f);
    strokeGlassRim(graphics, segments.time(), TradingWorkstationChromeV1.HEADER_RADIUS, 1f, 0.82f);
    strokeGlassRim(
        graphics, segments.account(), TradingWorkstationChromeV1.HEADER_RADIUS, 1f, 0.82f);
    strokeGlassRim(graphics, segments.close(), TradingWorkstationChromeV1.HEADER_RADIUS, 1f, 0.82f);
  }

  private static void fillRoundedHeaderSegment(
      Graphics2D graphics, Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    RoundRectangle2D.Float shape =
        roundedHeaderShape(bounds, TradingWorkstationChromeV1.HEADER_RADIUS);
    graphics.setPaint(
        new GradientPaint(
            0f,
            bounds.y(),
            withAlpha(color, TradingWorkstationSurfaceV1.headerTopAlpha(alpha)),
            0f,
            bounds.bottom(),
            withAlpha(color, alpha)));
    graphics.fill(shape);
  }

  private static RoundRectangle2D.Float roundedHeaderShape(
      TradingWorkstationLayoutV1.Bounds bounds, float radius) {
    float clamped =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    float diameter = clamped * 2f;
    return new RoundRectangle2D.Float(
        bounds.x(), bounds.y(), bounds.width(), bounds.height(), diameter, diameter);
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
    CompanyResearchContentV1 content = previewCompanyResearchContent(candidate, viewHeight);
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

  /**
   * 新公司页预览：只构造共享 CompanyResearchContentV1，实际像素由生产 retained 视图绘制。
   *
   * <p>样本中的四类页面分别覆盖仪表盘、分栏明细、新闻筛选列表和空候选状态；所有文案在 传入内容模型前完成当前语言解析，确保英文预览测到真实宽度而不是事后逐字替换。
   */
  private static CompanyResearchContentV1 previewCompanyResearchContent(
      boolean candidate, int viewHeight) {
    List<String> labels = new java.util.ArrayList<String>();
    for (CompanyResearchSectionV1 section : CompanyResearchSectionV1.ordered()) {
      labels.add(companyResearchSectionLabel(section));
    }
    int selected = COMPANY_RESEARCH_SECTION.index();
    if (candidate) {
      CompanyResearchContentV1.MetricsBlockV1 metrics =
          CompanyResearchContentV1.metrics(
              "",
              Arrays.asList(
                  new CompanyResearchContentV1.MetricV1(
                      t("上市状态"),
                      t(PreviewCatalogSampleV1.CANDIDATE_SHORT_STATUS),
                      "",
                      CompanyResearchContentV1.ToneV1.INFO),
                  new CompanyResearchContentV1.MetricV1(
                      t("势力"),
                      t(PreviewCatalogSampleV1.CANDIDATE_FACTION),
                      "AAB",
                      CompanyResearchContentV1.ToneV1.TEXT),
                  new CompanyResearchContentV1.MetricV1(
                      t("行业"),
                      t(PreviewCatalogSampleV1.CANDIDATE_CATEGORY),
                      "",
                      CompanyResearchContentV1.ToneV1.TEXT),
                  new CompanyResearchContentV1.MetricV1(
                      t("市场证据"),
                      t("N/A"),
                      t(PreviewCatalogSampleV1.CANDIDATE_CATALOG_STATUS),
                      CompanyResearchContentV1.ToneV1.MUTED)));
      CompanyResearchContentV1.SignalPanelV1 signal =
          new CompanyResearchContentV1.SignalPanelV1(
              t("当前经营与估值信号"),
              t("中性"),
              CompanyResearchContentV1.ToneV1.MUTED,
              0L,
              0L,
              t("N/A"),
              t("N/A"),
              Collections.singletonList(
                  new CompanyResearchContentV1.ProgressItemV1(
                      t("上市市场证据"), t("N/A"), 0f, CompanyResearchContentV1.ToneV1.MUTED)),
              Collections.<CompanyResearchContentV1.ProgressItemV1>emptyList(),
              "",
              t("该公司尚未上市。"));
      CompanyResearchContentV1.CoveragePanelV1 coverage =
          new CompanyResearchContentV1.CoveragePanelV1(
              t("研究覆盖"),
              t("N/A"),
              0f,
              Arrays.asList(
                  new CompanyResearchContentV1.StatV1(t("覆盖市场"), "0"),
                  new CompanyResearchContentV1.StatV1(t("观察窗口"), "0")),
              t("行业与主要供给商品"),
              t("N/A"),
              t("覆盖市场"),
              Collections.<String>emptyList(),
              t("覆盖来源"),
              Collections.<CompanyResearchContentV1.ProgressItemV1>emptyList());
      CompanyResearchContentV1.NewsFeedBlockV1 news =
          CompanyResearchContentV1.newsFeed(
              t("近期资讯"), "", null, Collections.<CompanyResearchContentV1.NewsCardV1>emptyList());
      return new CompanyResearchContentV1(
          labels,
          selected,
          Collections.<CompanyResearchContentV1.BlockV1>singletonList(
              CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
          null);
    }
    switch (COMPANY_RESEARCH_SECTION) {
      case OPERATIONS_ASSETS:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("经营资产"),
                    t("产能、设施利用率与供给覆盖"),
                    Arrays.asList(
                        previewMetric(
                            t("产线数量"), "8", t("6 个来源"), CompanyResearchContentV1.ToneV1.TEXT),
                        previewMetric(
                            t("设施利用率"), "78%", t("较上月 +3%"), CompanyResearchContentV1.ToneV1.FOCUS),
                        previewMetric(
                            t("覆盖市场"), "6", t("观察窗口 12"), CompanyResearchContentV1.ToneV1.TEXT)),
                    t("设施利用率"),
                    Arrays.asList(
                        previewProgress(
                            t("采矿设施"), "84%", 0.84f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("精炼设施"), "72%", 0.72f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("物流码头"), "61%", 0.61f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("重型机械"), "68%", 0.68f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("供给与覆盖"),
                    Arrays.asList(t("铁矿石"), t("精炼金属"), t("重型机械")),
                    t("覆盖市场 6 · 观察窗口 12"),
                    0.924f,
                    "92.4%",
                    t("设施分布"),
                    Arrays.asList(
                        previewDetail(
                            t("阿克斯尼亚"), "84%", t("4 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("深锚站"), "78%", t("3 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("奥斯提亚港"), "61%", t("2 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("风蚀中枢"), "68%", t("2 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("其他市场"), "92.4%", t("6 个市场"), CompanyResearchContentV1.ToneV1.FOCUS)),
                    t("关键摘要"),
                    Arrays.asList(
                        previewKeyValue(t("产线数量"), "8"),
                        previewKeyValue(t("设施利用率"), "78%"),
                        previewKeyValue(t("覆盖市场"), "6"),
                        previewKeyValue(t("观察窗口"), "12")))),
            null);
      case FINANCIALS:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("财务"),
                    t("收入、成本与利润率趋势"),
                    Arrays.asList(
                        previewMetric(
                            t("月营业收入"),
                            "513.00M",
                            t("同比 +4.8%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        previewMetric(
                            t("经营维护"),
                            "342.00M",
                            t("同比 +1.2%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        previewMetric(
                            t("经营利润"),
                            "171.00M",
                            t("利润率 33.3%"),
                            CompanyResearchContentV1.ToneV1.TEXT)),
                    t("季度趋势"),
                    Arrays.asList(
                        previewProgress(
                            t("收入"), "92%", 0.92f, CompanyResearchContentV1.ToneV1.FOCUS),
                        previewProgress(
                            t("经营维护"), "61%", 0.61f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("经营利润"), "33%", 0.33f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("利润率"), "74%", 0.74f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("覆盖证据"),
                    Arrays.asList(t("本季 +4.8%"), t("近四季稳定"), t("覆盖 6/6")),
                    t("收入覆盖 6/6 · 维护覆盖 6/6"),
                    0.924f,
                    "92.4%",
                    t("季度进展"),
                    Arrays.asList(
                        previewDetail(
                            "Q1", "148.00M", "+3.2%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        previewDetail(
                            "Q2", "154.00M", "+4.1%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        previewDetail(
                            "Q3", "159.00M", "+5.0%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        previewDetail(
                            "Q4", "171.00M", "+7.5%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        previewDetail(
                            t("滚动四季"),
                            "617.00M",
                            "+8.2%",
                            CompanyResearchContentV1.ToneV1.POSITIVE)),
                    t("关键摘要"),
                    Arrays.asList(
                        previewKeyValue(t("月营业收入"), "513.00M"),
                        previewKeyValue(t("经营维护"), "342.00M"),
                        previewKeyValue(t("经营利润"), "171.00M"),
                        previewKeyValue(t("利润率"), "33.3%")))),
            null);
      case OWNERSHIP:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("股东股本"),
                    t("股本结构、主要股东与我的持股"),
                    Arrays.asList(
                        previewMetric(
                            t("总股本"), "10.00M", t("冻结于上市日"), CompanyResearchContentV1.ToneV1.TEXT),
                        previewMetric(
                            t("我的持股"),
                            "120",
                            t("占比 0.0012%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        previewMetric(
                            t("月股息"), "184.00", t("预估"), CompanyResearchContentV1.ToneV1.TEXT)),
                    t("股本结构"),
                    Arrays.asList(
                        previewProgress(
                            t("创始团队"), "52%", 0.52f, CompanyResearchContentV1.ToneV1.FOCUS),
                        previewProgress(
                            t("机构持股"), "28%", 0.28f, CompanyResearchContentV1.ToneV1.FOCUS),
                        previewProgress(
                            t("自由流通"), "20%", 0.20f, CompanyResearchContentV1.ToneV1.INFO),
                        previewProgress(
                            t("我的持股"), "2%", 0.02f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("主要股东"),
                    Arrays.asList(t("创始 52%"), t("机构 28%"), t("流通 20%")),
                    t("我的持股 120 · 月股息预估 184.00"),
                    0.924f,
                    "92.4%",
                    t("持股明细"),
                    Arrays.asList(
                        previewDetail(
                            t("创始团队"), "5.20M sh", "52.0%", CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("机构持股"), "2.80M sh", "28.0%", CompanyResearchContentV1.ToneV1.FOCUS),
                        previewDetail(
                            t("自由流通"), "2.00M sh", "20.0%", CompanyResearchContentV1.ToneV1.INFO),
                        previewDetail(
                            t("我的持股"), "120 sh", "0.0012%", CompanyResearchContentV1.ToneV1.INFO),
                        previewDetail(
                            t("合计"), "10.00M sh", "100.0%", CompanyResearchContentV1.ToneV1.FOCUS)),
                    t("关键摘要"),
                    Arrays.asList(
                        previewKeyValue(t("总股本"), "10.00M"),
                        previewKeyValue(t("我的持股"), "120"),
                        previewKeyValue(t("自由流通"), "20.0%"),
                        previewKeyValue(t("月股息"), "184.00")))),
            null);
      case NEWS:
        return previewCompanyNewsBoard(labels, selected, viewHeight);
      case OVERVIEW:
      default:
        return previewCompanyOverview(labels, selected);
    }
  }

  private static CompanyResearchContentV1 previewCompanyOverview(
      List<String> labels, int selected) {
    CompanyResearchContentV1.MetricsBlockV1 metrics =
        CompanyResearchContentV1.metrics(
            "",
            Arrays.asList(
                new CompanyResearchContentV1.MetricV1(
                    t("最新价"),
                    "1,367.70",
                    t("↑ 0.09% 当日"),
                    CompanyResearchContentV1.ToneV1.POSITIVE,
                    new float[] {1348f, 1352f, 1349f, 1358f, 1363f, 1361f, 1367.70f}),
                new CompanyResearchContentV1.MetricV1(
                    t("市值"),
                    "13.68B",
                    t("总股本 1,000 万股"),
                    CompanyResearchContentV1.ToneV1.TEXT,
                    new float[] {13.48f, 13.52f, 13.49f, 13.58f, 13.63f, 13.61f, 13.68f}),
                previewMetric(
                    t("月营业收入"),
                    "513.00M",
                    t("月经营结果（估算） +171.00M"),
                    CompanyResearchContentV1.ToneV1.POSITIVE),
                previewMetric(
                    t("基本面参考"),
                    "1,688.00",
                    t("↑ 23.4% 空间"),
                    CompanyResearchContentV1.ToneV1.FOCUS)));
    CompanyResearchContentV1.SignalPanelV1 signal =
        new CompanyResearchContentV1.SignalPanelV1(
            t("当前经营与估值信号"),
            t("偏多"),
            CompanyResearchContentV1.ToneV1.POSITIVE,
            533_500L,
            43_200L,
            t("多 92.5%"),
            t("空 7.5%"),
            Arrays.asList(
                previewProgress(
                    t("经营快报"), "+171.00M", 0.82f, CompanyResearchContentV1.ToneV1.POSITIVE),
                previewProgress(t("估值空间"), "+10.2%", 0.62f, CompanyResearchContentV1.ToneV1.FOCUS),
                previewProgress(t("经营利润率"), "33.3%", 0.66f, CompanyResearchContentV1.ToneV1.INFO)),
            Arrays.asList(
                previewProgress("Q1", "128", 0.75f, CompanyResearchContentV1.ToneV1.INFO),
                previewProgress("Q2", "145", 0.85f, CompanyResearchContentV1.ToneV1.INFO),
                previewProgress("Q3", "155", 0.91f, CompanyResearchContentV1.ToneV1.INFO),
                previewProgress("Q4", "171", 1f, CompanyResearchContentV1.ToneV1.FOCUS)),
            t("季度经营利润"),
            t("经营利润率 33.3% · 6/6 来源"));
    CompanyResearchContentV1.CoveragePanelV1 coverage =
        new CompanyResearchContentV1.CoveragePanelV1(
            t("经营覆盖"),
            "92.4%",
            0.924f,
            Arrays.asList(
                new CompanyResearchContentV1.StatV1(t("覆盖市场"), "6"),
                new CompanyResearchContentV1.StatV1(t("观察窗口"), "12")),
            t("主要供给"),
            t("铁矿石、精炼金属、重型机械"),
            t("覆盖市场"),
            Arrays.asList(t("阿克斯尼亚"), t("深锚站"), t("奥斯提亚港")),
            t("覆盖来源"),
            Arrays.asList(
                previewProgress(t("经营记录"), "96%", 0.96f, CompanyResearchContentV1.ToneV1.FOCUS),
                previewProgress(t("市场需求"), "91%", 0.91f, CompanyResearchContentV1.ToneV1.FOCUS),
                previewProgress(t("成本资料"), "89%", 0.89f, CompanyResearchContentV1.ToneV1.FOCUS)));
    CompanyResearchContentV1.NewsFeedBlockV1 news =
        CompanyResearchContentV1.newsFeed(
            t("近期资讯"),
            t("查看全部 →"),
            TradingWorkstationPreview::previewNoOp,
            previewNewsCards(false).subList(0, 3));
    return new CompanyResearchContentV1(
        labels,
        selected,
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
        null);
  }

  private static CompanyResearchContentV1 previewCompanyNewsBoard(
      List<String> labels, int selected, int viewHeight) {
    List<CompanyResearchContentV1.NewsFilterV1> filters =
        Arrays.asList(
            previewNewsFilter("all", t("全部"), 0),
            previewNewsFilter("operations", t("经营"), 0),
            previewNewsFilter("risk", t("风险"), 0),
            previewNewsFilter("corporate", t("公司行动"), 0));
    int pageSize = CompanyResearchViewV1.newsPageCapacity(viewHeight);
    List<CompanyResearchContentV1.NewsCardV1> all = previewNewsCards(true);
    int pageCount = Math.max(1, (all.size() + pageSize - 1) / pageSize);
    List<CompanyResearchContentV1.NewsCardV1> pageCards =
        all.size() <= pageSize ? all : all.subList(0, pageSize);
    CompanyResearchContentV1.NewsBoardBlockV1 board =
        CompanyResearchContentV1.newsBoard(
            t("公司资讯"), filters, t("本月"), pageCards, t("当前分类没有可显示的资讯。"));
    CompanyResearchContentV1.PagerV1 pager =
        pageCount <= 1
            ? null
            : new CompanyResearchContentV1.PagerV1(
                t("页") + " 1/" + pageCount,
                t("上一页"),
                t("下一页"),
                false,
                true,
                TradingWorkstationPreview::previewNoOp,
                TradingWorkstationPreview::previewNoOp);
    return new CompanyResearchContentV1(
        labels,
        selected,
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(board),
        pager);
  }

  private static CompanyResearchContentV1.NewsFilterV1 previewNewsFilter(
      String id, String label, int selectedIndex) {
    int index = id.equals("all") ? 0 : id.equals("operations") ? 1 : id.equals("risk") ? 2 : 3;
    return new CompanyResearchContentV1.NewsFilterV1(
        id, label, selectedIndex == index, true, TradingWorkstationPreview::previewNoOp);
  }

  private static List<CompanyResearchContentV1.NewsCardV1> previewNewsCards(boolean full) {
    List<CompanyResearchContentV1.NewsCardV1> cards =
        new java.util.ArrayList<CompanyResearchContentV1.NewsCardV1>();
    cards.add(
        previewNewsCard(
            "q1",
            "03-26",
            t("经营报告"),
            CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
            t("科尔文材料集团2026年第一季度经营快报：盈利"),
            t("公司目前覆盖 6 个市场，整体数据覆盖率 92.4%；经营收入与产能利用率同步改善。"),
            t("经营收入保持增长，资产基础与总股本数据已更新。"),
            t("2026 年第一季度"),
            t("盈利"),
            CompanyResearchContentV1.ToneV1.POSITIVE,
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    cards.add(
        previewNewsCard(
            "risk-1",
            "03-24",
            t("风险"),
            CompanyResearchContentV1.NewsCategoryV1.RISK,
            t("红条誓言者集结舰队，目标指向阿克斯尼亚"),
            t("远征进入准备阶段，目标市场及其产业链公司风险敞口上升。"),
            t("远征车队正在准备封锁并尝试占领目标星球，目标市场与当地产业链公司面临风险敞口；行动仍可能被防御力量或谈判中止。"),
            t("阿克斯尼亚"),
            t("偏空 -0.0108%"),
            CompanyResearchContentV1.ToneV1.NEGATIVE,
            PlayerFactionColorPresetV1.AMBER.displayArgb()));
    cards.add(
        previewNewsCard(
            "corp-1",
            "03-22",
            t("公司行动"),
            CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
            t("科尔文材料集团完成第二轮上市观察"),
            t("公司完成两轮完整观察并进入挂牌交易状态，后续交易与披露按上市规则执行。"),
            t("公司完成两轮完整观察并进入挂牌交易状态。上市状态变化会先反映到公司新闻与覆盖权重，实际经营影响仍需后续财务数据确认。"),
            t("公司"),
            t("中性"),
            CompanyResearchContentV1.ToneV1.INFO,
            PlayerFactionColorPresetV1.BLUE.displayArgb()));
    if (full) {
      cards.add(
          previewNewsCard(
              "ops-1",
              "03-20",
              t("经营"),
              CompanyResearchContentV1.NewsCategoryV1.OPERATIONS,
              t("阿克斯尼亚重型机械产线完成升级"),
              t("产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。"),
              t("产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。对相关材料公司而言，设备投资能否转化为持续现金流比单日涨幅更重要。"),
              t("阿克斯尼亚"),
              t("偏多 +0.0160%"),
              CompanyResearchContentV1.ToneV1.POSITIVE,
              PlayerFactionColorPresetV1.CYAN.displayArgb()));
      cards.add(
          previewNewsCard(
              "risk-2",
              "03-18",
              t("风险"),
              CompanyResearchContentV1.NewsCategoryV1.RISK,
              t("风蚀中枢护航费率上升，物流成本承压"),
              t("区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。"),
              t("区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。价格和成交会先于财报反映压力，后续仍需核对库存、航线与公司披露。"),
              t("风蚀中枢"),
              t("偏空 -0.0252%"),
              CompanyResearchContentV1.ToneV1.NEGATIVE,
              PlayerFactionColorPresetV1.AMBER.displayArgb()));
      cards.add(
          previewNewsCard(
              "ops-2",
              "03-15",
              t("经营"),
              CompanyResearchContentV1.NewsCategoryV1.OPERATIONS,
              t("深锚站至阿克斯尼亚航线恢复"),
              t("航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。"),
              t("航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。市场将观察实际成交能否维持，以及库存回补是否转化为持续订单。"),
              t("深锚站"),
              t("偏多 +0.0122%"),
              CompanyResearchContentV1.ToneV1.POSITIVE,
              PlayerFactionColorPresetV1.CYAN.displayArgb()));
      cards.add(
          previewNewsCard(
              "corp-2",
              "03-12",
              t("公司行动"),
              CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
              t("科尔文材料集团确定本期股权登记日"),
              t("本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。"),
              t("本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。登记与派息安排会进入公司行动档案，实际金额以结算记录为准。"),
              t("公司"),
              t("中性"),
              CompanyResearchContentV1.ToneV1.INFO,
              PlayerFactionColorPresetV1.BLUE.displayArgb()));
      cards.add(
          previewNewsCard(
              "risk-3",
              "03-10",
              t("风险"),
              CompanyResearchContentV1.NewsCategoryV1.RISK,
              t("主力精炼设施维护成本上升"),
              t("阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。"),
              t("阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。后续需要关注停工时长、替代供给和公司是否调整产量或售价。"),
              t("阿克斯尼亚"),
              t("偏空 -0.0084%"),
              CompanyResearchContentV1.ToneV1.NEGATIVE,
              PlayerFactionColorPresetV1.AMBER.displayArgb()));
    }
    return cards;
  }

  private static CompanyResearchContentV1.NewsCardV1 previewNewsCard(
      String id,
      String date,
      String category,
      CompanyResearchContentV1.NewsCategoryV1 kind,
      String title,
      String summary,
      String body,
      String market,
      String bias,
      CompanyResearchContentV1.ToneV1 tone,
      int companyColor) {
    return new CompanyResearchContentV1.NewsCardV1(
        id,
        date,
        category,
        kind,
        title,
        summary,
        // 生产正文以导语段开头，详情弹窗会把它去掉重复前缀后作为唯一摘要展示；
        // 预览也必须保持同样的“导语 + 展开 + 背景解读”顺序，避免详情里出现两遍导语。
        summary
            + "\n\n"
            + body
            + "\n\n"
            + t("后续仍需结合市场成交、产能变化、库存与公司披露继续核验。本页展示的是当前已提交快照，不会替代后续财报与结算记录。")
            + "\n\n"
            + t("阅读这类资讯时，应区分已经兑现的经营结果、正在发生的市场事件和仍停留在计划阶段的安排，避免把单一事件直接等同于长期现金流。"),
        market,
        bias,
        tone,
        Arrays.asList(
            new CompanyResearchContentV1.NewsHighlightV1(
                PreviewCatalogSampleV1.DEFAULT_COMPANY, companyColor),
            new CompanyResearchContentV1.NewsHighlightV1(
                t("风险"), CompanyResearchContentV1.ToneV1.WARNING),
            new CompanyResearchContentV1.NewsHighlightV1(bias, tone)),
        TradingWorkstationPreview::previewNoOp);
  }

  private static CompanyResearchContentV1.MetricV1 previewMetric(
      String label, String value, String caption, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.MetricV1(label, value, caption, tone);
  }

  private static CompanyResearchContentV1.MetricV1 previewMetricWithTone(
      String label, String value, String caption, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.MetricV1(label, value, caption, tone);
  }

  private static CompanyResearchContentV1.ProgressItemV1 previewProgress(
      String label, String value, float progress, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.ProgressItemV1(label, value, progress, tone);
  }

  private static CompanyResearchContentV1.DetailRowV1 previewDetail(
      String label, String value, String trailing, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.DetailRowV1(label, value, trailing, tone);
  }

  private static CompanyResearchContentV1.KeyValueV1 previewKeyValue(String label, String value) {
    return new CompanyResearchContentV1.KeyValueV1(label, value);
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

  private static String companyResearchSectionLabel(CompanyResearchSectionV1 section) {
    switch (section) {
      case OVERVIEW:
        return "概览";
      case OPERATIONS_ASSETS:
        return "经营资产";
      case FINANCIALS:
        return "财务";
      case OWNERSHIP:
        return "股东股本";
      case NEWS:
        return "资讯";
      default:
        throw new IllegalArgumentException("unsupported company section: " + section);
    }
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

  private static void drawMetricBox(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      String label,
      String value,
      Color color) {
    int left = Math.round(x);
    int top = Math.round(y);
    int right = Math.round(x + width);
    int bottom = Math.round(y + height);
    graphics.setColor(
        new Color(PANEL_ALT.getRed(), PANEL_ALT.getGreen(), PANEL_ALT.getBlue(), 232));
    graphics.fillRoundRect(left, top, Math.max(1, right - left), Math.max(1, bottom - top), 8, 8);
    graphics.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 28));
    graphics.fillRoundRect(left, top, Math.max(1, right - left), Math.max(1, bottom - top), 8, 8);
    graphics.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 208));
    graphics.fillRect(left + 10, top, Math.max(1, Math.min(34, right - left - 20)), 2);
    graphics.setColor(new Color(EDGE.getRed(), EDGE.getGreen(), EDGE.getBlue(), 42));
    graphics.fillRect(left + 8, bottom - 1, Math.max(1, right - left - 16), 1);
    graphics.setFont(new Font("Dialog", Font.PLAIN, 10));
    graphics.setColor(MUTED);
    drawTextFitted(graphics, label, x + 9f, y + 18f, width - 18f);
    graphics.setFont(new Font("Monospaced", Font.BOLD, 14));
    graphics.setColor(color);
    drawTextFitted(graphics, value, x + 9f, y + 42f, width - 18f);
  }

  /** 分组线由短强调段和渐隐尾线组成，避免每个数据行都被满宽横线切开。 */
  private static void drawSectionRule(Graphics2D graphics, float x, float y, float width) {
    int emphasis = Math.min(24, Math.max(1, (int) width));
    graphics.setColor(new Color(EDGE.getRed(), EDGE.getGreen(), EDGE.getBlue(), 180));
    graphics.drawLine((int) x, (int) y, (int) x + emphasis, (int) y);
    int segments = Math.max(1, Math.min(48, (int) ((width - emphasis) / 4f)));
    float segmentWidth = Math.max(1f, (width - emphasis) / segments);
    for (int index = 0; index < segments; index++) {
      int alpha = Math.max(0, 80 - index * 80 / segments);
      graphics.setColor(new Color(EDGE.getRed(), EDGE.getGreen(), EDGE.getBlue(), alpha));
      int left = (int) (x + emphasis + index * segmentWidth);
      int right = (int) (x + emphasis + (index + 1) * segmentWidth);
      graphics.drawLine(left, (int) y, Math.max(left + 1, right), (int) y);
    }
  }

  private static void drawSectionLabel(Graphics2D graphics, String text, float x, float y) {
    graphics.setFont(new Font("Dialog", Font.BOLD, 12));
    graphics.setColor(MUTED);
    graphics.drawString(PreviewCopyV1.t(text), (int) x, (int) y);
  }

  private static void drawTextFitted(
      Graphics2D graphics, String text, float x, float y, float maxWidth) {
    graphics.drawString(fittedText(graphics, text, maxWidth), (int) x, (int) y);
  }

  private static void drawTextRightFitted(
      Graphics2D graphics, String text, float x, float y, float maxWidth) {
    String source = fittedText(graphics, text, maxWidth);
    int textWidth = graphics.getFontMetrics().stringWidth(source);
    int textX = Math.round(x + maxWidth - textWidth);
    graphics.drawString(source, textX, (int) y);
  }

  private static void drawTextCentered(
      Graphics2D graphics, String text, float x, float y, float maxWidth) {
    String source = fittedText(graphics, text, maxWidth);
    int textWidth = graphics.getFontMetrics().stringWidth(source);
    int textX = Math.round(x + Math.max(0f, maxWidth - textWidth) * 0.5f);
    graphics.drawString(source, textX, (int) y);
  }

  private static String buttonText(String text) {
    return PreviewCopyV1.t(text == null ? "" : text);
  }

  private static String fittedText(Graphics2D graphics, String text, float maxWidth) {
    String source = PreviewCopyV1.t(text == null ? "" : text);
    int sourceWidth = graphics.getFontMetrics().stringWidth(source);
    if (sourceWidth <= maxWidth) {
      return source;
    }
    String suffix = "...";
    int suffixWidth = graphics.getFontMetrics().stringWidth(suffix);
    int length = source.length();
    while (length > 0
        && graphics.getFontMetrics().stringWidth(source.substring(0, length)) + suffixWidth
            > maxWidth) {
      length--;
    }
    String fitted = source.substring(0, length) + suffix;
    PreviewCopyV1.reportTruncation(source, maxWidth, sourceWidth);
    return fitted;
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

  private static void fillRoundedPanel(
      Graphics2D graphics,
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean outline,
      long animationTimeNanos) {
    fillRoundedPanel(graphics, color, bounds, alpha, radius, true, outline, animationTimeNanos);
  }

  private static void fillRoundedPanelSolid(
      Graphics2D graphics,
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean outline,
      long animationTimeNanos) {
    fillRoundedPanel(graphics, color, bounds, alpha, radius, false, outline, animationTimeNanos);
  }

  private static void fillRoundedPanel(
      Graphics2D graphics,
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean gradient,
      boolean outline,
      long animationTimeNanos) {
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    if (REDESIGN_PREVIEW) {
      // 内容区是交易工作台的功能面板，保持圆角与低干扰边界；只有顶部命令栏
      // 和外壳使用白色装甲，避免整个终端变成一堆切角方盒。
      PreviewRedesignPrimitivesV1.panel(
          graphics,
          bounds.x(),
          bounds.y(),
          bounds.width(),
          bounds.height(),
          color,
          PreviewRedesignPrimitivesV1.LINE);
      drawPanelLightBeams(graphics, bounds, alpha, animationTimeNanos);
      return;
    }
    java.awt.Shape shape = roundedPanelShape(bounds, radius);
    Color topColor =
        withAlpha(color, gradient ? TradingWorkstationSurfaceV1.panelTopAlpha(alpha) : alpha);
    Color bottomColor =
        withAlpha(
            color, gradient ? alpha * TradingWorkstationSurfaceV1.PANEL_BOTTOM_FACTOR : alpha);
    if (!gradient) {
      graphics.setColor(withAlpha(color, alpha));
    } else {
      graphics.setPaint(
          new GradientPaint(
              0f,
              bounds.y(),
              topColor,
              0f,
              Math.max(bounds.y() + 1f, bounds.bottom()),
              bottomColor));
    }
    graphics.fill(shape);
    if (outline) {
      strokeGlassRim(graphics, bounds, radius, 1f, 1f);
    }
    drawPanelLightBeams(graphics, bounds, alpha, animationTimeNanos);
  }

  /** 按共享 Chrome 计划在当前面板上叠冷色顶光，保持与运行时 GL 同一方向、宽度和透明度。 */
  private static void drawPanelLightBeams(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      float surfaceAlpha,
      long animationTimeNanos) {
    float[] beams = new float[TradingWorkstationChromeV1.PANEL_LIGHT_FLOAT_COUNT];
    int count = TradingWorkstationChromeV1.writePanelLightBeams(bounds, animationTimeNanos, beams);
    if (count <= 0) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      for (int index = 0; index < count; index++) {
        int offset = index * TradingWorkstationChromeV1.LIGHT_BEAM_STRIDE;
        Color lightColor =
            new Color(
                index == 1
                    ? TradingWorkstationPaletteV1.FLOW_CORE
                    : TradingWorkstationPaletteV1.FLOW_LIGHT,
                true);
        float alpha = Math.max(0f, Math.min(1f, surfaceAlpha * beams[offset + 5]));
        g.setColor(withAlpha(lightColor, alpha));
        g.setStroke(
            new BasicStroke(
                Math.max(1f, beams[offset + 4]), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        g.drawLine(
            Math.round(beams[offset]),
            Math.round(beams[offset + 1]),
            Math.round(beams[offset + 2]),
            Math.round(beams[offset + 3]));
      }
    } finally {
      g.dispose();
    }
  }

  /** 与运行期同叠外圈冷色细线、半透明浅蓝玻璃带和内侧白色高光。 */
  private static void strokeGlassRim(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      float radius,
      float alpha,
      float bandScale) {
    if (bounds.width() <= 2f || bounds.height() <= 2f) {
      return;
    }
    float scale = Math.max(0.6f, Math.min(1.2f, bandScale));
    float outerInset = 0.55f;
    float tintInset = 1.55f * scale;
    float highlightInset = 2.75f * scale;
    float safeRadius =
        Math.max(1f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    strokeInsetRounded(
        graphics,
        bounds,
        outerInset,
        Math.max(1f, safeRadius - outerInset),
        EDGE,
        TradingWorkstationChromeV1.GLASS_RIM_OUTER_ALPHA * alpha,
        TradingWorkstationChromeV1.GLASS_RIM_OUTER_WIDTH);
    strokeInsetRounded(
        graphics,
        bounds,
        tintInset,
        Math.max(1f, safeRadius - tintInset),
        new Color(TradingWorkstationChromeV1.GLASS_RIM_TINT_RGB),
        TradingWorkstationChromeV1.GLASS_RIM_TINT_ALPHA * alpha,
        TradingWorkstationChromeV1.GLASS_RIM_TINT_WIDTH * scale);
    strokeInsetRounded(
        graphics,
        bounds,
        highlightInset,
        Math.max(1f, safeRadius - highlightInset),
        new Color(TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_RGB),
        TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_ALPHA * alpha,
        TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_WIDTH);
  }

  private static void strokeInsetRounded(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      float inset,
      float radius,
      Color color,
      float alpha,
      float width) {
    float x = bounds.x() + inset;
    float y = bounds.y() + inset;
    float w = Math.max(1f, bounds.width() - inset * 2f);
    float h = Math.max(1f, bounds.height() - inset * 2f);
    float clampedRadius = Math.max(0f, Math.min(radius, Math.min(w, h) * 0.5f));
    graphics.setColor(withAlpha(color, alpha));
    graphics.setStroke(new BasicStroke(Math.max(1f, width)));
    graphics.draw(new RoundRectangle2D.Float(x, y, w, h, clampedRadius * 2f, clampedRadius * 2f));
  }

  private static RoundRectangle2D.Float roundedPanelShape(
      TradingWorkstationLayoutV1.Bounds bounds, float radius) {
    float clamped =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    float diameter = clamped * 2f;
    return new RoundRectangle2D.Float(
        bounds.x(), bounds.y(), bounds.width(), bounds.height(), diameter, diameter);
  }

  private static Path2D.Float spacecraftPanelShape(
      float x, float y, float width, float height, float largeCut, float smallCut) {
    // 参考科幻 HUD 的非对称八边形框：左上与右下大切角，另外两角只做小倒角。
    float cutX = Math.min(largeCut, Math.max(2f, width * 0.2f));
    float cutY = Math.min(largeCut, Math.max(2f, height * 0.2f));
    float smallX = Math.min(smallCut, Math.max(1.5f, width * 0.12f));
    float smallY = Math.min(smallCut, Math.max(1.5f, height * 0.12f));
    Path2D.Float shape = new Path2D.Float();
    shape.moveTo(x + cutX, y);
    shape.lineTo(x + width - smallX, y);
    shape.lineTo(x + width, y + smallY);
    shape.lineTo(x + width, y + height - cutY);
    shape.lineTo(x + width - cutX, y + height);
    shape.lineTo(x + smallX, y + height);
    shape.lineTo(x, y + height - smallY);
    shape.lineTo(x, y + cutY);
    shape.closePath();
    return shape;
  }

  private static Color withAlpha(Color color, float alpha) {
    return new Color(
        color.getRed(),
        color.getGreen(),
        color.getBlue(),
        Math.max(0, Math.min(255, Math.round(alpha * 255f))));
  }

  private static void drawPreviewHoverAccents(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds) {
    graphics.setStroke(new BasicStroke(1.25f));
    for (TradingWorkstationChromeV1.SegmentV1 segment :
        TradingWorkstationChromeV1.hoverAccentSegments(bounds)) {
      Color color = chromeToneColor(segment.tone());
      graphics.setColor(
          new Color(
              color.getRed(),
              color.getGreen(),
              color.getBlue(),
              Math.max(0, Math.min(255, Math.round(segment.alpha() * 255f)))));
      graphics.drawLine(
          Math.round(segment.x1()),
          Math.round(segment.y1()),
          Math.round(segment.x2()),
          Math.round(segment.y2()));
    }
    graphics.setStroke(new BasicStroke(1f));
  }

  private static Color chromeToneColor(TradingWorkstationChromeV1.Tone tone) {
    switch (tone) {
      case ACCENT:
        return ACCENT;
      case INFO:
        return INFO;
      case WARM:
        return WARM;
      case EDGE:
      default:
        return EDGE;
    }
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
    refreshPreviewThemeColors();
  }

  /** 主题必须先激活再刷新这些 Color 快照，防止类加载时的默认白色板覆盖深色预览。 */
  private static void refreshPreviewThemeColors() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    HEADER = new Color(TradingWorkstationPaletteV1.HEADER, true);
    NAV = new Color(TradingWorkstationPaletteV1.NAV, true);
    PANEL = new Color(colors.surface(), true);
    PANEL_ALT = new Color(colors.surfaceAlternate(), true);
    CHART = new Color(TradingWorkstationPaletteV1.CHART, true);
    EDGE = new Color(colors.border(), true);
    GRID = new Color(TradingWorkstationPaletteV1.GRID, true);
    TEXT = new Color(colors.text(), true);
    MUTED = new Color(colors.mutedText(), true);
    ACCENT = new Color(colors.focus(), true);
    INFO = new Color(colors.info(), true);
    WARM = new Color(colors.warm(), true);
  }

  private static Color directionUpColor() {
    return new Color(UiTheme.defaults().colors().positive(), true);
  }

  private static void drawButton(
      Graphics2D graphics, float x, float y, float width, float height, String label, Color color) {
    int left = Math.round(x);
    int top = Math.round(y);
    int right = Math.round(x + width);
    int bottom = Math.round(y + height);
    boolean primary = color.equals(ACCENT) || color.equals(directionUpColor());
    boolean tertiary = color.equals(MUTED) || (color.equals(EDGE) && height <= 20f);
    boolean neutral = color.equals(TEXT);
    int bx = left + 1;
    int by = top + 1;
    int bw = Math.max(1, right - left - 2);
    int bh = Math.max(1, bottom - top - 2);
    float radius = Math.min(8f, Math.min(bw, bh) * 0.5f);
    RoundRectangle2D.Float shape = buttonRoundedShape(bx, by, bw, bh, radius);
    float toneMix = primary ? 0.27f : tertiary || neutral ? 0.05f : 0.13f;
    Color topColor =
        withAlpha(mixColor(PANEL_ALT, color, toneMix + 0.04f), tertiary ? 0.66f : 0.93f);
    Color bottomColor =
        withAlpha(
            mixColor(mixColor(PANEL_ALT, color, toneMix), PANEL, 0.22f), tertiary ? 0.64f : 0.95f);
    graphics.setPaint(
        new GradientPaint(0f, by, topColor, 0f, Math.max(by + 1, by + bh), bottomColor));
    graphics.fill(shape);
    graphics.setStroke(new BasicStroke(1f));
    graphics.setColor(
        withAlpha(
            primary ? mixColor(color, Color.WHITE, 0.22f) : EDGE,
            primary ? 0.48f : tertiary ? 0.18f : 0.32f));
    graphics.draw(shape);
    graphics.setStroke(new BasicStroke(1f));
    graphics.setColor(
        withAlpha(
            neutral ? EDGE : mixColor(color, Color.WHITE, 0.34f),
            primary ? 0.42f : tertiary ? 0.18f : 0.34f));
    int highlightInset = Math.max(2, Math.round(radius));
    graphics.fillRect(bx + highlightInset + 2, by + 1, Math.max(1, bw - highlightInset * 2 - 4), 1);
    graphics.setColor(withAlpha(color, primary ? 0.88f : tertiary ? 0.44f : 0.68f));
    graphics.fillRect(bx + 1, by + 4, primary ? 2 : 1, Math.max(1, bh - 8));
    graphics.setColor(withAlpha(color, primary ? 0.48f : tertiary ? 0.34f : 0.28f));
    graphics.fillRect(bx + 5, by + bh - 2, Math.max(1, bw - 10), 1);
    graphics.setColor(withAlpha(primary ? TEXT : mixColor(color, TEXT, 0.50f), 0.96f));
    graphics.setFont(new Font("Dialog", Font.BOLD, Math.max(10, Math.min(12, (int) height - 7))));
    String fitted = buttonText(label);
    int textWidth = graphics.getFontMetrics().stringWidth(fitted);
    if (textWidth + 6 > Math.round(width)) {
      throw new IllegalStateException(
          "button label exceeds preview bounds: "
              + fitted
              + " text="
              + textWidth
              + " width="
              + Math.round(width));
    }
    graphics.drawString(
        fitted, (int) (x + Math.max(3f, (width - textWidth) * 0.5f)), (int) (y + height * 0.68f));
  }

  private static RoundRectangle2D.Float buttonRoundedShape(
      float x, float y, float width, float height, float radius) {
    float diameter = Math.max(0f, radius) * 2f;
    return new RoundRectangle2D.Float(x, y, width, height, diameter, diameter);
  }

  private static Color mixColor(Color first, Color second, float ratio) {
    float clamped = Math.max(0f, Math.min(1f, ratio));
    float inverse = 1f - clamped;
    return new Color(
        Math.round(first.getRed() * inverse + second.getRed() * clamped),
        Math.round(first.getGreen() * inverse + second.getGreen() * clamped),
        Math.round(first.getBlue() * inverse + second.getBlue() * clamped),
        255);
  }
}
