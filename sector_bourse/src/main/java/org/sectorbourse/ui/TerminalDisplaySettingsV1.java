/*
 * 职责：保存经过范围校验的终端显示策略，包括行数、金额缩写、玩家势力预设色、预览、初始工作区和运行日志级别。
 * 边界：设置只影响呈现；不得改变账本、订单、风险、存档或业务哈希。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 单个交易终端实例共享的不可变玩家显示策略。 */
public final class TerminalDisplaySettingsV1 {
  /** 默认活动订单可见行数。 */
  public static final int DEFAULT_VISIBLE_ORDER_LIMIT = 5;

  /** 活动订单行数下限。 */
  public static final int MIN_VISIBLE_ORDER_LIMIT = 1;

  /** 活动订单行数上限。 */
  public static final int MAX_VISIBLE_ORDER_LIMIT = 100;

  /** 默认近期成交可见行数。 */
  public static final int DEFAULT_VISIBLE_FILL_LIMIT = 5;

  /** 近期成交行数下限。 */
  public static final int MIN_VISIBLE_FILL_LIMIT = 1;

  /** 近期成交行数上限。 */
  public static final int MAX_VISIBLE_FILL_LIMIT = 100;

  /** 默认市场列表可见行数。 */
  public static final int DEFAULT_VISIBLE_MARKET_LIMIT = 8;

  /** 市场列表行数下限。 */
  public static final int MIN_VISIBLE_MARKET_LIMIT = 1;

  /** 市场列表行数上限。 */
  public static final int MAX_VISIBLE_MARKET_LIMIT = 64;

  /** 默认单行行业标识数。 */
  public static final int DEFAULT_VISIBLE_INDUSTRY_LIMIT = 16;

  /** 单行行业标识数下限。 */
  public static final int MIN_VISIBLE_INDUSTRY_LIMIT = 1;

  /** 单行行业标识数上限。 */
  public static final int MAX_VISIBLE_INDUSTRY_LIMIT = 128;

  /** 默认单市场行业名称数。 */
  public static final int DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT = 4;

  /** 单市场行业名称数下限。 */
  public static final int MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT = 1;

  /** 单市场行业名称数上限。 */
  public static final int MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT = 32;

  /** 默认打开的工作区。 */
  public static final WorkspaceId DEFAULT_INITIAL_WORKSPACE = WorkspaceId.INSTRUMENT;

  /** 默认显示经济预览。 */
  public static final boolean DEFAULT_SHOW_ECONOMY_PREVIEW = true;

  /** 默认显示 NPC 参与者开盘资金流归因。 */
  public static final boolean DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION = true;

  /** 默认允许进入诊断工作区。 */
  public static final boolean DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE = true;

  /** 默认记录 UI 概要日志。 */
  public static final boolean DEFAULT_UI_LOGGING_ENABLED = true;

  /** 默认不记录逐控件、逐行和逐帧细节。 */
  public static final boolean DEFAULT_UI_LOGGING_DETAILED = false;

  /** 默认播放终端入场标题交叉过渡。 */
  public static final boolean DEFAULT_REDUCE_MOTION = false;

  /** 默认玩家势力公司名预设色。 */
  public static final PlayerFactionColorPresetV1 DEFAULT_PLAYER_FACTION_COLOR_PRESET =
      PlayerFactionColorPresetV1.DEFAULT;

  /** 默认使用炭黑终端外观；浅色模式仍保留蓝色主操作按钮。 */
  public static final TerminalThemeModeV1 DEFAULT_THEME_MODE = TerminalThemeModeV1.DEFAULT;

  /** 大额信用点是否使用 K/M/B/T 缩写。 */
  private final boolean abbreviateLargeCreditAmounts;

  /** 玩家选择的涨跌方向配色约定。 */
  private final PriceDirectionColorConvention directionColorConvention;

  /** 玩家势力公司名使用的预设色。 */
  private final PlayerFactionColorPresetV1 playerFactionColorPreset;

  /** 交易终端黑白外观模式；只影响呈现，不影响业务或存档。 */
  private final TerminalThemeModeV1 themeMode;

  /** 活动订单最大可见行数。 */
  private final int visibleOrderLimit;

  /** 近期成交最大可见行数。 */
  private final int visibleFillLimit;

  /** 市场预览最大可见行数。 */
  private final int visibleMarketLimit;

  /** 单行最多显示的行业标识数。 */
  private final int visibleIndustryLimit;

  /** 单个经济市场最多显示的行业名称数。 */
  private final int industryNamesPerMarketLimit;

  /** 是否展示详细只读经济预览。 */
  private final boolean showEconomyPreview;

  /** 是否展示 NPC 参与者归因。 */
  private final boolean showParticipantAttribution;

  /** 诊断工作区是否可导航。 */
  private final boolean showDiagnosticsWorkspace;

  /** 终端打开时选中的一级工作区。 */
  private final WorkspaceId initialWorkspace;

  /** 是否记录交易终端运行日志。 */
  private final boolean uiLoggingEnabled;

  /** 是否记录详细诊断日志。 */
  private final boolean uiLoggingDetailed;

  /** 是否减少动效并直接显示完整主界面。 */
  private final boolean reduceMotion;

  /** 创建经过范围校验的显示设置；限制越界或初始工作区被隐藏时拒绝构造。 */
  public TerminalDisplaySettingsV1(
      boolean abbreviateLargeCreditAmounts,
      PriceDirectionColorConvention directionColorConvention,
      int visibleOrderLimit,
      int visibleFillLimit,
      int visibleMarketLimit,
      int visibleIndustryLimit,
      int industryNamesPerMarketLimit,
      boolean showEconomyPreview,
      boolean showParticipantAttribution,
      boolean showDiagnosticsWorkspace,
      WorkspaceId initialWorkspace,
      boolean uiLoggingEnabled,
      boolean uiLoggingDetailed,
      boolean reduceMotion) {
    this(
        abbreviateLargeCreditAmounts,
        directionColorConvention,
        visibleOrderLimit,
        visibleFillLimit,
        visibleMarketLimit,
        visibleIndustryLimit,
        industryNamesPerMarketLimit,
        showEconomyPreview,
        showParticipantAttribution,
        showDiagnosticsWorkspace,
        initialWorkspace,
        uiLoggingEnabled,
        uiLoggingDetailed,
        reduceMotion,
        DEFAULT_PLAYER_FACTION_COLOR_PRESET);
  }

  /** 创建带玩家势力预设色的显示设置；其余字段沿用同一校验契约。 */
  public TerminalDisplaySettingsV1(
      boolean abbreviateLargeCreditAmounts,
      PriceDirectionColorConvention directionColorConvention,
      int visibleOrderLimit,
      int visibleFillLimit,
      int visibleMarketLimit,
      int visibleIndustryLimit,
      int industryNamesPerMarketLimit,
      boolean showEconomyPreview,
      boolean showParticipantAttribution,
      boolean showDiagnosticsWorkspace,
      WorkspaceId initialWorkspace,
      boolean uiLoggingEnabled,
      boolean uiLoggingDetailed,
      boolean reduceMotion,
      PlayerFactionColorPresetV1 playerFactionColorPreset) {
    this(
        abbreviateLargeCreditAmounts,
        directionColorConvention,
        visibleOrderLimit,
        visibleFillLimit,
        visibleMarketLimit,
        visibleIndustryLimit,
        industryNamesPerMarketLimit,
        showEconomyPreview,
        showParticipantAttribution,
        showDiagnosticsWorkspace,
        initialWorkspace,
        uiLoggingEnabled,
        uiLoggingDetailed,
        reduceMotion,
        playerFactionColorPreset,
        DEFAULT_THEME_MODE);
  }

  /** 创建带黑白外观模式的完整显示设置；其余字段沿用同一校验契约。 */
  public TerminalDisplaySettingsV1(
      boolean abbreviateLargeCreditAmounts,
      PriceDirectionColorConvention directionColorConvention,
      int visibleOrderLimit,
      int visibleFillLimit,
      int visibleMarketLimit,
      int visibleIndustryLimit,
      int industryNamesPerMarketLimit,
      boolean showEconomyPreview,
      boolean showParticipantAttribution,
      boolean showDiagnosticsWorkspace,
      WorkspaceId initialWorkspace,
      boolean uiLoggingEnabled,
      boolean uiLoggingDetailed,
      boolean reduceMotion,
      PlayerFactionColorPresetV1 playerFactionColorPreset,
      TerminalThemeModeV1 themeMode) {
    this.abbreviateLargeCreditAmounts = abbreviateLargeCreditAmounts;
    this.directionColorConvention =
        Objects.requireNonNull(directionColorConvention, "directionColorConvention");
    this.playerFactionColorPreset =
        Objects.requireNonNull(playerFactionColorPreset, "playerFactionColorPreset");
    this.themeMode = Objects.requireNonNull(themeMode, "themeMode");
    this.visibleOrderLimit =
        requireRange(
            visibleOrderLimit,
            MIN_VISIBLE_ORDER_LIMIT,
            MAX_VISIBLE_ORDER_LIMIT,
            "visibleOrderLimit");
    this.visibleFillLimit =
        requireRange(
            visibleFillLimit, MIN_VISIBLE_FILL_LIMIT, MAX_VISIBLE_FILL_LIMIT, "visibleFillLimit");
    this.visibleMarketLimit =
        requireRange(
            visibleMarketLimit,
            MIN_VISIBLE_MARKET_LIMIT,
            MAX_VISIBLE_MARKET_LIMIT,
            "visibleMarketLimit");
    this.visibleIndustryLimit =
        requireRange(
            visibleIndustryLimit,
            MIN_VISIBLE_INDUSTRY_LIMIT,
            MAX_VISIBLE_INDUSTRY_LIMIT,
            "visibleIndustryLimit");
    this.industryNamesPerMarketLimit =
        requireRange(
            industryNamesPerMarketLimit,
            MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT,
            MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT,
            "industryNamesPerMarketLimit");
    this.showEconomyPreview = showEconomyPreview;
    this.showParticipantAttribution = showParticipantAttribution;
    this.showDiagnosticsWorkspace = showDiagnosticsWorkspace;
    this.uiLoggingEnabled = uiLoggingEnabled;
    this.uiLoggingDetailed = uiLoggingEnabled && uiLoggingDetailed;
    this.reduceMotion = reduceMotion;
    this.initialWorkspace =
        WorkspaceId.canonicalForNavigation(
            Objects.requireNonNull(initialWorkspace, "initialWorkspace"));
    if (!showDiagnosticsWorkspace && this.initialWorkspace == WorkspaceId.DIAGNOSTICS) {
      throw new IllegalArgumentException(
          "initialWorkspace cannot be DIAGNOSTICS when the diagnostics workspace is hidden");
    }
  }

  /** 创建稳定默认显示设置。 */
  public static TerminalDisplaySettingsV1 defaults() {
    return new TerminalDisplaySettingsV1(
        true,
        PriceDirectionColorConvention.CHINESE,
        DEFAULT_VISIBLE_ORDER_LIMIT,
        DEFAULT_VISIBLE_FILL_LIMIT,
        DEFAULT_VISIBLE_MARKET_LIMIT,
        DEFAULT_VISIBLE_INDUSTRY_LIMIT,
        DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT,
        DEFAULT_SHOW_ECONOMY_PREVIEW,
        DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION,
        DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE,
        DEFAULT_INITIAL_WORKSPACE,
        DEFAULT_UI_LOGGING_ENABLED,
        DEFAULT_UI_LOGGING_DETAILED,
        DEFAULT_REDUCE_MOTION,
        DEFAULT_PLAYER_FACTION_COLOR_PRESET);
  }

  public boolean abbreviateLargeCreditAmounts() {
    return abbreviateLargeCreditAmounts;
  }

  public PriceDirectionColorConvention directionColorConvention() {
    return directionColorConvention;
  }

  /** 返回玩家势力公司名预设色。 */
  public PlayerFactionColorPresetV1 playerFactionColorPreset() {
    return playerFactionColorPreset;
  }

  /** 返回终端黑白外观模式。 */
  public TerminalThemeModeV1 themeMode() {
    return themeMode;
  }

  /** 返回仅替换外观模式的新不可变设置；业务默认值和可见性限制保持不变。 */
  public TerminalDisplaySettingsV1 withThemeMode(TerminalThemeModeV1 nextThemeMode) {
    return new TerminalDisplaySettingsV1(
        abbreviateLargeCreditAmounts,
        directionColorConvention,
        visibleOrderLimit,
        visibleFillLimit,
        visibleMarketLimit,
        visibleIndustryLimit,
        industryNamesPerMarketLimit,
        showEconomyPreview,
        showParticipantAttribution,
        showDiagnosticsWorkspace,
        initialWorkspace,
        uiLoggingEnabled,
        uiLoggingDetailed,
        reduceMotion,
        playerFactionColorPreset,
        nextThemeMode);
  }

  public int visibleOrderLimit() {
    return visibleOrderLimit;
  }

  public int visibleFillLimit() {
    return visibleFillLimit;
  }

  public int visibleMarketLimit() {
    return visibleMarketLimit;
  }

  public int visibleIndustryLimit() {
    return visibleIndustryLimit;
  }

  public int industryNamesPerMarketLimit() {
    return industryNamesPerMarketLimit;
  }

  public boolean showEconomyPreview() {
    return showEconomyPreview;
  }

  public boolean showParticipantAttribution() {
    return showParticipantAttribution;
  }

  public boolean showDiagnosticsWorkspace() {
    return showDiagnosticsWorkspace;
  }

  public WorkspaceId initialWorkspace() {
    return initialWorkspace;
  }

  /** 返回是否启用交易终端运行日志。 */
  public boolean uiLoggingEnabled() {
    return uiLoggingEnabled;
  }

  /** 返回是否启用详细 UI 诊断日志。 */
  public boolean uiLoggingDetailed() {
    return uiLoggingDetailed;
  }

  /** 是否处于开发者诊断模式；它与详细日志共用同一安全开关。 */
  public boolean developerMode() {
    return uiLoggingDetailed;
  }

  /** 返回是否减少动效并跳过终端入场交叉过渡。 */
  public boolean reduceMotion() {
    return reduceMotion;
  }

  /** 判断工作区是否应出现在导航中并可作为目标。 */
  public boolean canNavigateTo(WorkspaceId workspace) {
    Objects.requireNonNull(workspace, "workspace");
    return showDiagnosticsWorkspace || workspace != WorkspaceId.DIAGNOSTICS;
  }

  private static int requireRange(int value, int minimum, int maximum, String field) {
    if (value < minimum || value > maximum) {
      throw new IllegalArgumentException(field + " must be in [" + minimum + ", " + maximum + "]");
    }
    return value;
  }
}
