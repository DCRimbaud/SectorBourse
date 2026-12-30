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
import java.util.List;
import javax.imageio.ImageIO;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.SectorBreadthTableViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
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

  private static final Color HEADER = new Color(TradingWorkstationPaletteV1.HEADER, true);
  private static final Color NAV = new Color(TradingWorkstationPaletteV1.NAV, true);
  private static final Color PANEL = new Color(TradingWorkstationPaletteV1.PANEL, true);
  private static final Color PANEL_ALT =
      new Color(TradingWorkstationPaletteV1.PANEL_ALTERNATE, true);
  private static final Color CHART = new Color(TradingWorkstationPaletteV1.CHART, true);
  private static final Color EDGE = new Color(TradingWorkstationPaletteV1.EDGE, true);
  private static final Color GRID = new Color(TradingWorkstationPaletteV1.GRID, true);
  private static final Color TEXT = new Color(TradingWorkstationPaletteV1.TEXT, true);
  private static final Color MUTED = new Color(TradingWorkstationPaletteV1.MUTED_TEXT, true);
  private static final Color ACCENT = new Color(TradingWorkstationPaletteV1.ACCENT, true);
  private static final Color INFO = new Color(TradingWorkstationPaletteV1.INFO, true);
  private static final Color WARM = new Color(0xffefb866, true);
  private static final int MASTER_SUPERSAMPLE = 2;
  private static final boolean REDESIGN_PREVIEW = Boolean.getBoolean("sxb.preview.redesign");
  private static final CompanyResearchSectionV1 COMPANY_RESEARCH_SECTION =
      parseCompanyResearchSection(System.getProperty("sxb.preview.companySection", "overview"));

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
    boolean orderHistory =
        workspace == Workspace.ORDERS && args.length == 5 && "history".equalsIgnoreCase(args[4]);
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
      // 生产 HeaderView 只负责文字、导航槽和焦点；命令栏的冷白装甲底板与时间/账户/关闭
      // 小卡片由宿主壳层先画。这里复刻生产 drawHeaderSegments 的层级，避免深色正文落到
      // 深色底盘上而看不见。
      TradingWorkstationLayoutV1.Bounds header = layout.header();
      PreviewRedesignPrimitivesV1.armorPanel(
          graphics,
          header.x() + 1f,
          header.y() + 1f,
          Math.max(1f, header.width() - 2f),
          Math.max(1f, header.height() - 2f),
          PreviewRedesignPrimitivesV1.CARD_ALT,
          PreviewRedesignPrimitivesV1.LINE);
      TradingWorkstationHeaderLayoutV1 segments =
          TradingWorkstationHeaderLayoutV1.resolve(header.width(), header.height());
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD,
          segments.time(),
          1f,
          TradingWorkstationChromeV1.HEADER_RADIUS,
          true);
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD,
          segments.account(),
          1f,
          TradingWorkstationChromeV1.HEADER_RADIUS,
          true);
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD,
          segments.close(),
          1f,
          TradingWorkstationChromeV1.HEADER_RADIUS,
          true);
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
            true);
      } else {
        fillRoundedPanel(
            graphics,
            PANEL,
            layout.marketWatch(),
            TradingWorkstationSurfaceV1.MARKET,
            TradingWorkstationChromeV1.PANEL_RADIUS,
            decorations);
      }
    }
    if (REDESIGN_PREVIEW) {
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD_ALT,
          layout.quote(),
          1f,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          true);
      fillRoundedPanelSolid(
          graphics,
          PreviewRedesignPrimitivesV1.CARD,
          layout.chart(),
          1f,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          true);
    } else {
      fillRoundedPanel(
          graphics,
          PANEL_ALT,
          layout.quote(),
          TradingWorkstationSurfaceV1.INFO_STRIP,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          decorations);
      fillRoundedPanel(
          graphics,
          CHART,
          layout.chart(),
          TradingWorkstationSurfaceV1.CHART,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          decorations);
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
              true);
        } else {
          fillRoundedPanelSolid(
              graphics,
              PANEL_ALT,
              inspectorBounds,
              layout.ticket().width() <= 0f
                  ? TradingWorkstationSurfaceV1.OVERLAY
                  : TradingWorkstationSurfaceV1.TICKET,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              decorations);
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
      PreviewContextHeaderV1.draw(
          graphics,
          layout.quote(),
          PreviewContextHeaderV1.contentFor(workspace.name(), orderHistory),
          frameTimeNanos);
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
              true);
        } else {
          fillRoundedPanelSolid(
              graphics,
              PANEL_ALT,
              inspectorBounds,
              layout.ticket().width() <= 0f
                  ? TradingWorkstationSurfaceV1.OVERLAY
                  : TradingWorkstationSurfaceV1.TICKET,
              TradingWorkstationChromeV1.PANEL_RADIUS,
              decorations);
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
      PreviewCopyV1.t("公司")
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
                PreviewCopyV1.t("消费品"), "+0.18%", SectorBreadthTableViewV1.ToneV1.POSITIVE));
    TradingWorkstationHeaderViewV1.Content content =
        new TradingWorkstationHeaderViewV1.Content(
            PreviewCopyV1.t("3月 26日, 206"),
            "12:21",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("净资产"), "1.24M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("现金余额"), "824.20K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("总负债"), "428.60K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1(
                    PreviewCopyV1.t("可用保证金"), "612.40K cr")),
            PreviewCopyV1.t("关闭"),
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
    AccountActivityModeV1 mode = AccountActivityModeV1.fromId(requested);
    if (mode == null) {
      throw new IllegalArgumentException("unknown account preview tab: " + requested);
    }
    return mode;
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
          // 活动/历史委托均由运行时同一 ReadOnlyDataViewV1 表、工具栏和选中行承载；
          // ordersContent 只切换确定性样本，不在预览侧重画委托卡片。
          PreviewReadOnlyDataV1.draw(
              clipped,
              area.x(),
              area.y(),
              Math.max(1f, contentRight - area.x()),
              area.height(),
              PreviewReadOnlyDataV1.ordersContent(orderHistory),
              true,
              frameTimeNanos);
          return;
        case ACCOUNT:
          // 账户四类活动页签共用同一 retained 页面；sxb.preview.accountTab 选择业务枚举，
          // 而不是切换另一套手绘账户布局。
          PreviewReadOnlyDataV1.draw(
              clipped,
              area.x(),
              area.y(),
              Math.max(1f, contentRight - area.x()),
              area.height(),
              PreviewReadOnlyDataV1.accountContent(previewAccountActivityMode()),
              true,
              frameTimeNanos);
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
          // 观景台沿用生产 ReadOnlyDataViewV1 + "porthole" 数据链表面提示：指标条位于顶部，
          // 其余高度交给透明舷窗，并保留和运行时一致的 portholeBounds() 几何。
          PreviewReadOnlyDataV1.draw(
              clipped,
              area.x(),
              area.y(),
              Math.max(1f, contentRight - area.x()),
              area.height(),
              PreviewReadOnlyDataV1.portholeContent(),
              true,
              "porthole",
              frameTimeNanos);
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
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(
          companyGraphics, view.portholeBounds(), animationTimeNanos);
    } finally {
      companyGraphics.dispose();
    }
  }

  private static CompanyResearchContentV1 previewCompanyResearchContent(
      boolean candidate, int viewHeight) {
    List<String> labels = new java.util.ArrayList<String>();
    for (CompanyResearchSectionV1 section : CompanyResearchSectionV1.ordered()) {
      labels.add(companyResearchSectionLabel(section));
    }
    List<CompanyResearchContentV1.BlockV1> blocks = new java.util.ArrayList<>();
    CompanyResearchContentV1.PagerV1 pager = null;
    if (candidate) {
      if (COMPANY_RESEARCH_SECTION != CompanyResearchSectionV1.OVERVIEW) {
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                companyResearchSectionLabel(COMPANY_RESEARCH_SECTION)));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.MUTED,
                "该页签暂无可验证的数据。"));
      } else {
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "目录公司档案"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "结构 目录候选   上市状态 " + PreviewCatalogSampleV1.CANDIDATE_SHORT_STATUS));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.TEXT,
                "所属势力 "
                    + PreviewCatalogSampleV1.CANDIDATE_FACTION
                    + "   行业 "
                    + PreviewCatalogSampleV1.CANDIDATE_CATEGORY
                    + "   目录状态 "
                    + PreviewCatalogSampleV1.CANDIDATE_CATALOG_STATUS));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "行业与主要供给商品"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.MUTED,
                "当前存档没有相关运营市场。"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.MUTED,
                "该公司尚未上市。"));
      }
      return new CompanyResearchContentV1(labels, COMPANY_RESEARCH_SECTION.index(), blocks, null);
    }
    switch (COMPANY_RESEARCH_SECTION) {
      case OVERVIEW:
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "公司详情"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "公司结构 行业财团   上市状态 已上市   有效观察期 12   数据覆盖率 92.4%"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "经营概况（估算）"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.TEXT,
                "当前市值 13.68B cr   公司资产（估算） 8.21B cr   月经营收入（估算） 513.00M cr   " + "覆盖市场 6"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "当前经营与估值信号"));
        blocks.add(previewSignalBalance());
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "经营快报 偏多 (+171.00M cr)   估值空间 偏多 (+10.2%, 基本面参考价 1,688.00, 单日收敛 +0.51%)"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "事件按来源权重、估值按每日 5％ 基本面收敛汇总；经营结果已计入参考价，不重复相加。"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "行业与主要供给商品"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "行业 采矿   主要供给商品 铁矿石、精炼金属、重型机械、稀土、精炼燃料、合金、舰船部件、精密仪器"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.INFO,
                "最近观察 206-03-07   数据限制 无"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "覆盖市场"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "阿斯克尼亚、深锚站、奥斯提亚港、风蚀中枢、晨星港、赫拉特站"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "公开资讯"));
        blocks.add(
            companyNewsTable(
                java.util.Arrays.asList(
                    new String[] {"206-03-05", "偏多", "工业投产", "+0.0195%", "深锚站"},
                    new String[] {"206-03-02", "偏空", "势力敌对", "-0.0252%", "风蚀中枢"}),
                new CompanyResearchContentV1.ToneV1[] {
                  CompanyResearchContentV1.ToneV1.POSITIVE, CompanyResearchContentV1.ToneV1.NEGATIVE
                }));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.INFO,
                "22 条未显示   资讯"));
        break;
      case OPERATIONS_ASSETS:
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "经营资产"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.TEXT,
                "当前市值 13.68B cr   公司资产（估算） 8.21B cr   月经营收入（估算） 513.00M cr   " + "覆盖市场 6"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "当前经营与估值信号"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "经营快报 偏多 (+171.00M cr)   估值空间 偏多 (+10.2%, 基本面参考价 1,688.00, 单日收敛 +0.51%)"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "行业与主要供给商品"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "行业 采矿   主要供给商品 铁矿石、精炼金属、重型机械、稀土、精炼燃料、合金、舰船部件、精密仪器、基础化工、消费品、农产、电子元件"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.INFO,
                "最近观察 206-03-07   数据限制 无"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "覆盖市场"));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "阿斯克尼亚、深锚站、奥斯提亚港、风蚀中枢、晨星港、赫拉特站"));
        break;
      case FINANCIALS:
        blocks.add(
            companyTable(
                "公司财务",
                previewColumns(
                    new String[] {"指标", "数值", "说明"},
                    new float[] {0.34f, 0.28f, 0.38f},
                    new int[] {110, 90, 150},
                    new org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment[] {
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.RIGHT,
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT
                    }),
                previewRows(
                    new String[][] {
                      {"当前市值", "13.68B cr", "当前价 × 总股本"},
                      {"公司资产", "8.21B cr", "市值 60%"},
                      {"估值空间", "+10.2%", "参考价 1,688.00"},
                      {"月经营收入", "513.00M cr", "6/6 项"},
                      {"月经营维护", "342.00M cr", "6/6 项"},
                      {"月经营结果", "+171.00M cr", "完整"},
                      {"剩余停产现金流损失", "9.77M cr (部分覆盖)", "1/2 个设施"},
                      {"1 日停产暴露", "162.86K cr (部分覆盖)", "1/2 个设施"},
                      {"60 日停产暴露", "9.77M cr (部分覆盖)", "1/2 个设施"},
                      {"120 日停产暴露", "19.54M cr (部分覆盖)", "1/2 个设施"},
                      {"永久损伤", "N/A", "1/2 个设施"},
                      {"重启成本", "N/A", "1/2 个设施"}
                    },
                    new CompanyResearchContentV1.ToneV1[] {
                      CompanyResearchContentV1.ToneV1.INFO,
                      CompanyResearchContentV1.ToneV1.TEXT,
                      CompanyResearchContentV1.ToneV1.POSITIVE,
                      CompanyResearchContentV1.ToneV1.INFO,
                      CompanyResearchContentV1.ToneV1.TEXT,
                      CompanyResearchContentV1.ToneV1.POSITIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE,
                      CompanyResearchContentV1.ToneV1.NEGATIVE
                    })));
        break;
      case OWNERSHIP:
        blocks.add(
            companyTable(
                "股本资料",
                previewColumns(
                    new String[] {"指标", "数值", "说明"},
                    new float[] {0.40f, 0.24f, 0.36f},
                    new int[] {130, 80, 140},
                    new org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment[] {
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.RIGHT,
                      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT
                    }),
                previewRows(
                    new String[][] {
                      {"总股本", "10.00M 股", "总股本"},
                      {"当前市值", "13.68B cr", "当前价 × 总股本"},
                      {"自由流通股本", "暂无", "暂无股东名册"}
                    },
                    new CompanyResearchContentV1.ToneV1[] {
                      CompanyResearchContentV1.ToneV1.INFO,
                      CompanyResearchContentV1.ToneV1.TEXT,
                      CompanyResearchContentV1.ToneV1.MUTED
                    })));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.INFO,
                "覆盖市场 6   数据限制 无"));
        break;
      case NEWS:
        String[][] sampleNews = {
          {"206-03-05", "偏多", "工业投产", "+0.0195%", "深锚站"},
          {"206-03-03", "-", "公司上市", "-", "公司"},
          {"206-03-02", "偏空", "势力敌对", "-0.0252%", "风蚀中枢"},
          {"206-03-01", "偏多", "贸易中断恢复", "+0.0040%", "阿斯克尼亚"},
          {"206-02-25", "偏空", "食品短缺", "-0.0072%", "奥斯提亚港"},
          {"206-02-18", "偏空", "设施停产延长", "-0.0108%", "晨星港"}
        };
        int capacity = CompanyResearchViewV1.newsPageCapacity(viewHeight);
        int visible = Math.min(capacity, sampleNews.length);
        String[][] visibleRows = new String[visible][];
        System.arraycopy(sampleNews, 0, visibleRows, 0, visible);
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "资讯"));
        blocks.add(previewSignalBalance());
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "事件按来源权重、估值按每日 5％ 基本面收敛汇总；经营结果已计入参考价，不重复相加。"));
        blocks.add(previewFundamentalDriversTable());
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "公开事件"));
        blocks.add(
            companyNewsTable(
                java.util.Arrays.asList(visibleRows),
                new CompanyResearchContentV1.ToneV1[] {
                  CompanyResearchContentV1.ToneV1.POSITIVE,
                  CompanyResearchContentV1.ToneV1.INFO,
                  CompanyResearchContentV1.ToneV1.NEGATIVE,
                  CompanyResearchContentV1.ToneV1.POSITIVE,
                  CompanyResearchContentV1.ToneV1.NEGATIVE,
                  CompanyResearchContentV1.ToneV1.NEGATIVE
                }));
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "公开事件压力已按来源权重折算，不含估值收敛。"));
        int pageCount =
            Math.max(1, (sampleNews.length + Math.max(1, capacity) - 1) / Math.max(1, capacity));
        int remaining = sampleNews.length - visible;
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                "页 1/"
                    + pageCount
                    + "   "
                    + sampleNews.length
                    + " 条事件"
                    + (remaining > 0 ? "   " + remaining + " 条未显示" : "")));
        if (pageCount > 1) {
          pager =
              new CompanyResearchContentV1.PagerV1(
                  "页 1/" + pageCount,
                  "上一页",
                  "下一页",
                  false,
                  true,
                  () -> previewNoOp(),
                  () -> previewNoOp());
        }
        break;
      default:
        throw new IllegalArgumentException(
            "unsupported company preview section: " + COMPANY_RESEARCH_SECTION);
    }
    return new CompanyResearchContentV1(labels, COMPANY_RESEARCH_SECTION.index(), blocks, pager);
  }

  private static CompanyResearchContentV1.TextBlockV1 companyText(
      CompanyResearchContentV1.TextRoleV1 role, CompanyResearchContentV1.ToneV1 tone, String text) {
    return CompanyResearchContentV1.text(role, tone, text);
  }

  private static CompanyResearchContentV1.SignalBalanceBlockV1 previewSignalBalance() {
    return CompanyResearchContentV1.signalBalance(533_500L, 43_200L);
  }

  private static CompanyResearchContentV1.TableBlockV1 previewFundamentalDriversTable() {
    return companyTable(
        "当前经营与估值信号",
        previewColumns(
            new String[] {"事件", "方向", "数值", "数据覆盖"},
            new float[] {0.16f, 0.12f, 0.20f, 0.52f},
            new int[] {72, 60, 90, 200},
            new org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment[] {
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.RIGHT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT
            }),
        previewRows(
            new String[][] {
              {"经营快报", "偏多", "+171.00M cr", "经营收入 513.00M cr · 经营维护 342.00M cr · 6/6 个来源"},
              {"估值空间", "偏多", "+10.2%", "基本面参考价 1,688.00 · 单日收敛 +0.51%"}
            },
            new CompanyResearchContentV1.ToneV1[] {
              CompanyResearchContentV1.ToneV1.POSITIVE, CompanyResearchContentV1.ToneV1.POSITIVE
            }));
  }

  private static List<CompanyResearchContentV1.ColumnV1> previewColumns(
      String[] headers,
      float[] weights,
      int[] minimumWidths,
      org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment[] alignments) {
    List<CompanyResearchContentV1.ColumnV1> result = new java.util.ArrayList<>();
    for (int index = 0; index < headers.length; index++) {
      result.add(
          new CompanyResearchContentV1.ColumnV1(
              headers[index], weights[index], minimumWidths[index], alignments[index]));
    }
    return result;
  }

  private static List<CompanyResearchContentV1.RowV1> previewRows(
      String[][] rows, CompanyResearchContentV1.ToneV1[] tones) {
    List<CompanyResearchContentV1.RowV1> result = new java.util.ArrayList<>();
    for (int index = 0; index < rows.length; index++) {
      result.add(
          new CompanyResearchContentV1.RowV1(
              "preview-" + index,
              java.util.Arrays.asList(rows[index]),
              index < tones.length ? tones[index] : CompanyResearchContentV1.ToneV1.TEXT));
    }
    return result;
  }

  private static CompanyResearchContentV1.TableBlockV1 companyNewsTable(
      List<String[]> rows, CompanyResearchContentV1.ToneV1[] tones) {
    return companyTable(
        "",
        previewColumns(
            new String[] {"日期", "方向", "事件", "有效压力", "市场"},
            new float[] {0.14f, 0.12f, 0.28f, 0.16f, 0.30f},
            new int[] {70, 64, 120, 82, 150},
            new org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment[] {
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.RIGHT,
              org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment.LEFT
            }),
        previewRows(rows.toArray(new String[rows.size()][]), tones));
  }

  private static CompanyResearchContentV1.TableBlockV1 companyTable(
      String title,
      List<CompanyResearchContentV1.ColumnV1> columns,
      List<CompanyResearchContentV1.RowV1> rows) {
    return CompanyResearchContentV1.table(title, columns, rows);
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
      PreviewTradingControlsV1.drawOrderSide(graphics, ticket, orderHistory, animationTimeNanos);
      return;
    }
    if (workspace == Workspace.ACCOUNT) {
      PreviewTradingControlsV1.drawWalletTicket(graphics, ticket, animationTimeNanos);
      return;
    }
    if (workspace == Workspace.MARKETS) {
      PreviewReadOnlyDataV1.draw(
          graphics,
          ticket.x(),
          ticket.y(),
          ticket.width(),
          ticket.height(),
          PreviewMarketScreenerV1.inspectorContent());
      return;
    }
    if (workspace == Workspace.COMPANY || workspace == Workspace.COMPANY_CANDIDATE) {
      PreviewSecondarySidePanelsV1.drawCompany(
          graphics, ticket, workspace == Workspace.COMPANY_CANDIDATE, animationTimeNanos);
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
      boolean outline) {
    fillRoundedPanel(graphics, color, bounds, alpha, radius, true, outline);
  }

  private static void fillRoundedPanelSolid(
      Graphics2D graphics,
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean outline) {
    fillRoundedPanel(graphics, color, bounds, alpha, radius, false, outline);
  }

  private static void fillRoundedPanel(
      Graphics2D graphics,
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean gradient,
      boolean outline) {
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
    // 未显式传预览覆盖值时交给 AUTO：中英文预览分别走区域默认，显式值仍模拟 LunaLib 覆盖。
    UiTheme.activateDirectionConvention(
        PreviewPriceDirectionColorConventionV1.fromSetting(
            System.getProperty("sxb.preview.directionColorConvention", "auto")),
        System.getProperty("sxb.preview.locale", "zh-CN"));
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
