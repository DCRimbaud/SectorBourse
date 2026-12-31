/*
 * 职责：把共享 Mod JSON 显示配置解析为受约束 TerminalDisplaySettingsV1。
 * 输入/输出：合并设置 JSON 输出金额、行数、工作区可见性、配色、初始工作区和开发者诊断策略。
 * 失败语义：字段缺失/越界/非法时逐项回退；隐藏诊断页不可作为初始工作区，改用总览。
 * 边界：配置错误只影响呈现，不修改账本、订单、存档或游戏对象；开发者模式只控制详细诊断，
 * 训练数据集由独立开关控制。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.math.BigDecimal;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.TerminalThemeModeV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;
import sxb.protocol.SxbTerminalDisplaySettingsInputV1T;

/** 从共享 Mod 设置文件加载可编辑交易终端显示策略。 */
public final class StarsectorCreditAmountDisplaySettings {
  /** 合并设置文件路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 终端显示配置节。 */
  public static final String DISPLAY_SECTION = "display";

  /** 大额金额缩写开关键。 */
  public static final String ABBREVIATE_LARGE_CREDIT_AMOUNTS_KEY = "abbreviateLargeCreditAmounts";

  /** 活动订单可见行数键。 */
  public static final String VISIBLE_ORDER_LIMIT_KEY = "visibleOrderLimit";

  /** 近期成交可见行数键。 */
  public static final String VISIBLE_FILL_LIMIT_KEY = "visibleFillLimit";

  /** 市场预览可见行数键。 */
  public static final String VISIBLE_MARKET_LIMIT_KEY = "visibleMarketLimit";

  /** 单行行业标识数量键。 */
  public static final String VISIBLE_INDUSTRY_LIMIT_KEY = "visibleIndustryLimit";

  /** 经济预览开关键。 */
  public static final String SHOW_ECONOMY_PREVIEW_KEY = "showEconomyPreview";

  /** NPC 参与者归因开关键。 */
  public static final String SHOW_PARTICIPANT_ATTRIBUTION_KEY = "showParticipantAttribution";

  /** 诊断工作区可见性键。 */
  public static final String SHOW_DIAGNOSTICS_WORKSPACE_KEY = "showDiagnosticsWorkspace";

  /** 初始工作区键。 */
  public static final String INITIAL_WORKSPACE_KEY = "initialWorkspace";

  /** 单市场行业名称数量键。 */
  public static final String INDUSTRY_NAMES_PER_MARKET_LIMIT_KEY = "industryNamesPerMarketLimit";

  /** 涨跌配色约定键。 */
  public static final String DIRECTION_COLOR_CONVENTION_KEY = "directionColorConvention";

  /** 玩家势力公司名预设色键。 */
  public static final String PLAYER_FACTION_COLOR_PRESET_KEY = "playerFactionColorPreset";

  /** 黑白终端外观模式键；当前只接受 dark/light 两个稳定标识。 */
  public static final String THEME_MODE_KEY = "themeMode";

  /** UI 运行日志开关。 */
  public static final String UI_LOGGING_ENABLED_KEY = "uiLoggingEnabled";

  /** UI 详细日志开关。 */
  public static final String UI_LOGGING_DETAILED_KEY = "uiLoggingDetailed";

  /** 开发者诊断模式开关；启用后同时提升 UI 和运行时阶段日志。 */
  public static final String DEVELOPER_MODE_KEY = "developerMode";

  /** 只读训练数据集采集开关；独立于开发者诊断模式，默认关闭。 */
  public static final String MARKET_DATASET_RECORDING_KEY = "marketDatasetRecordingEnabled";

  /** 默认不录训练数据集，避免正常游玩时每个游戏日同步落盘。 */
  public static final boolean DEFAULT_MARKET_DATASET_RECORDING_ENABLED = false;

  /** 减少动效开关；开启时直接显示完整工作台。 */
  public static final String REDUCE_MOTION_KEY = "reduceMotion";

  public static final int DEFAULT_VISIBLE_ORDER_LIMIT =
      TerminalDisplaySettingsV1.DEFAULT_VISIBLE_ORDER_LIMIT;
  public static final int DEFAULT_VISIBLE_FILL_LIMIT =
      TerminalDisplaySettingsV1.DEFAULT_VISIBLE_FILL_LIMIT;
  public static final int MIN_VISIBLE_ORDER_LIMIT =
      TerminalDisplaySettingsV1.MIN_VISIBLE_ORDER_LIMIT;
  public static final int MAX_VISIBLE_ORDER_LIMIT =
      TerminalDisplaySettingsV1.MAX_VISIBLE_ORDER_LIMIT;
  public static final int MIN_VISIBLE_FILL_LIMIT = TerminalDisplaySettingsV1.MIN_VISIBLE_FILL_LIMIT;
  public static final int MAX_VISIBLE_FILL_LIMIT = TerminalDisplaySettingsV1.MAX_VISIBLE_FILL_LIMIT;
  public static final int DEFAULT_VISIBLE_MARKET_LIMIT =
      TerminalDisplaySettingsV1.DEFAULT_VISIBLE_MARKET_LIMIT;
  public static final int MIN_VISIBLE_MARKET_LIMIT =
      TerminalDisplaySettingsV1.MIN_VISIBLE_MARKET_LIMIT;
  public static final int MAX_VISIBLE_MARKET_LIMIT =
      TerminalDisplaySettingsV1.MAX_VISIBLE_MARKET_LIMIT;
  public static final int DEFAULT_VISIBLE_INDUSTRY_LIMIT =
      TerminalDisplaySettingsV1.DEFAULT_VISIBLE_INDUSTRY_LIMIT;
  public static final int MIN_VISIBLE_INDUSTRY_LIMIT =
      TerminalDisplaySettingsV1.MIN_VISIBLE_INDUSTRY_LIMIT;
  public static final int MAX_VISIBLE_INDUSTRY_LIMIT =
      TerminalDisplaySettingsV1.MAX_VISIBLE_INDUSTRY_LIMIT;
  public static final int DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT =
      TerminalDisplaySettingsV1.DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT;
  public static final int MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT =
      TerminalDisplaySettingsV1.MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT;
  public static final int MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT =
      TerminalDisplaySettingsV1.MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT;
  public static final boolean DEFAULT_SHOW_ECONOMY_PREVIEW =
      TerminalDisplaySettingsV1.DEFAULT_SHOW_ECONOMY_PREVIEW;
  public static final boolean DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION =
      TerminalDisplaySettingsV1.DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION;
  public static final boolean DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE =
      TerminalDisplaySettingsV1.DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE;
  public static final boolean DEFAULT_UI_LOGGING_ENABLED =
      TerminalDisplaySettingsV1.DEFAULT_UI_LOGGING_ENABLED;
  public static final boolean DEFAULT_UI_LOGGING_DETAILED =
      TerminalDisplaySettingsV1.DEFAULT_UI_LOGGING_DETAILED;
  public static final boolean DEFAULT_REDUCE_MOTION =
      TerminalDisplaySettingsV1.DEFAULT_REDUCE_MOTION;
  public static final String DEFAULT_THEME_MODE = TerminalDisplaySettingsV1.DEFAULT_THEME_MODE.id();
  public static final String DEFAULT_INITIAL_WORKSPACE =
      TerminalDisplaySettingsV1.DEFAULT_INITIAL_WORKSPACE.id();

  private static final Logger LOG = Global.getLogger(StarsectorCreditAmountDisplaySettings.class);

  private StarsectorCreditAmountDisplaySettings() {}

  /**
   * 加载一份一致的显示设置快照。
   *
   * <p>各字段独立回退；若初始工作区指向已隐藏的诊断页，则回退到总览，避免构造不可达导航状态。
   */
  public static TerminalDisplaySettingsV1 load() {
    TerminalDisplaySettingsV1 defaults = TerminalDisplaySettingsV1.defaults();
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      StarsectorTerminalDisplaySettingsResolverV1.ResolutionV1 resolution =
          StarsectorTerminalDisplaySettingsResolverV1.INSTANCE.resolve(toTyped(merged));
      for (String warning : resolution.warnings()) {
        LOG.warn("[SXB][UI] Display setting fallback: " + warning);
      }
      return resolution.settings().withThemeMode(themeMode(merged));
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][UI] Display settings could not be read; using player defaults.", failure);
      return defaults;
    }
  }

  /** 读取仅影响呈现的黑白模式；未知值回退深色，不让外部配置破坏终端启动。 */
  static TerminalThemeModeV1 themeMode(JSONObject merged) {
    if (merged == null || !merged.has(THEME_MODE_KEY) || merged.isNull(THEME_MODE_KEY)) {
      return TerminalDisplaySettingsV1.DEFAULT_THEME_MODE;
    }
    Object raw = merged.opt(THEME_MODE_KEY);
    if (!(raw instanceof String)) {
      return TerminalDisplaySettingsV1.DEFAULT_THEME_MODE;
    }
    return TerminalThemeModeV1.fromValue((String) raw)
        .orElse(TerminalDisplaySettingsV1.DEFAULT_THEME_MODE);
  }

  /** 把合并显示 JSON 映射为 ABI84 typed 输入；供生产解析与离线桥接测试共用。 */
  static SxbTerminalDisplaySettingsInputV1T toTyped(JSONObject source) throws JSONException {
    SxbTerminalDisplaySettingsInputV1T target = new SxbTerminalDisplaySettingsInputV1T();
    copyBoolean(
        source,
        ABBREVIATE_LARGE_CREDIT_AMOUNTS_KEY,
        target::setHasAbbreviateLargeCreditAmounts,
        target::setAbbreviateLargeCreditAmounts);
    if (source.has(DIRECTION_COLOR_CONVENTION_KEY)
        && !source.isNull(DIRECTION_COLOR_CONVENTION_KEY)) {
      target.setDirectionColorConvention(requireString(source, DIRECTION_COLOR_CONVENTION_KEY));
    }
    if (source.has(PLAYER_FACTION_COLOR_PRESET_KEY)
        && !source.isNull(PLAYER_FACTION_COLOR_PRESET_KEY)) {
      target.setPlayerFactionColorPreset(requireString(source, PLAYER_FACTION_COLOR_PRESET_KEY));
    }
    copyLong(
        source,
        VISIBLE_ORDER_LIMIT_KEY,
        target::setHasVisibleOrderLimit,
        target::setVisibleOrderLimit);
    copyLong(
        source,
        VISIBLE_FILL_LIMIT_KEY,
        target::setHasVisibleFillLimit,
        target::setVisibleFillLimit);
    copyLong(
        source,
        VISIBLE_MARKET_LIMIT_KEY,
        target::setHasVisibleMarketLimit,
        target::setVisibleMarketLimit);
    copyLong(
        source,
        VISIBLE_INDUSTRY_LIMIT_KEY,
        target::setHasVisibleIndustryLimit,
        target::setVisibleIndustryLimit);
    copyLong(
        source,
        INDUSTRY_NAMES_PER_MARKET_LIMIT_KEY,
        target::setHasIndustryNamesPerMarketLimit,
        target::setIndustryNamesPerMarketLimit);
    copyBoolean(
        source,
        SHOW_ECONOMY_PREVIEW_KEY,
        target::setHasShowEconomyPreview,
        target::setShowEconomyPreview);
    copyBoolean(
        source,
        SHOW_PARTICIPANT_ATTRIBUTION_KEY,
        target::setHasShowParticipantAttribution,
        target::setShowParticipantAttribution);
    copyBoolean(
        source,
        SHOW_DIAGNOSTICS_WORKSPACE_KEY,
        target::setHasShowDiagnosticsWorkspace,
        target::setShowDiagnosticsWorkspace);
    if (source.has(INITIAL_WORKSPACE_KEY) && !source.isNull(INITIAL_WORKSPACE_KEY)) {
      target.setInitialWorkspace(requireString(source, INITIAL_WORKSPACE_KEY));
    }
    copyBoolean(
        source,
        UI_LOGGING_ENABLED_KEY,
        target::setHasUiLoggingEnabled,
        target::setUiLoggingEnabled);
    copyBoolean(
        source,
        UI_LOGGING_DETAILED_KEY,
        target::setHasUiLoggingDetailed,
        target::setUiLoggingDetailed);
    copyBoolean(source, DEVELOPER_MODE_KEY, target::setHasDeveloperMode, target::setDeveloperMode);
    copyBoolean(source, REDUCE_MOTION_KEY, target::setHasReduceMotion, target::setReduceMotion);
    return target;
  }

  private static void copyBoolean(
      JSONObject source,
      String key,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.Consumer<Boolean> valueSetter)
      throws JSONException {
    if (!source.has(key) || source.isNull(key)) {
      return;
    }
    Object value = source.get(key);
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(key + " must be a boolean");
    }
    boolean checked = ((Boolean) value).booleanValue();
    hasSetter.accept(Boolean.TRUE);
    valueSetter.accept(Boolean.valueOf(checked));
  }

  private static void copyLong(
      JSONObject source,
      String key,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter)
      throws JSONException {
    if (!source.has(key) || source.isNull(key)) {
      return;
    }
    Object value = source.get(key);
    long checked;
    if (value instanceof Byte
        || value instanceof Short
        || value instanceof Integer
        || value instanceof Long) {
      checked = ((Number) value).longValue();
    } else if (value instanceof BigDecimal) {
      checked = ((BigDecimal) value).longValueExact();
    } else {
      throw new IllegalArgumentException(key + " must be an integer");
    }
    hasSetter.accept(Boolean.TRUE);
    valueSetter.accept(checked);
  }

  private static String requireString(JSONObject source, String key) throws JSONException {
    Object value = source.get(key);
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(key + " must be a string");
    }
    return (String) value;
  }

  /** 读取大额信用点是否使用紧凑数量级后缀；缺失或非法时回退默认值。 */
  public static boolean loadAbbreviationEnabled() {
    return load().abbreviateLargeCreditAmounts();
  }

  /** 读取原生小对话框中的活动订单行数；缺失或越界时回退默认值。 */
  public static int loadVisibleOrderLimit() {
    return load().visibleOrderLimit();
  }

  /** 读取订单工作区近期成交行数；缺失或越界时回退默认值。 */
  public static int loadVisibleFillLimit() {
    return load().visibleFillLimit();
  }

  /** 读取玩家涨跌配色约定；非法值回退到美股式绿涨红跌。 */
  public static PriceDirectionColorConvention loadDirectionColorConvention() {
    return load().directionColorConvention();
  }

  /** 读取玩家势力公司名预设色；缺失或非法时回退默认紫色。 */
  public static PlayerFactionColorPresetV1 loadPlayerFactionColorPreset() {
    return load().playerFactionColorPreset();
  }

  /** 读取只读经济预览的市场行数；缺失或越界时回退默认值。 */
  public static int loadVisibleMarketLimit() {
    return load().visibleMarketLimit();
  }

  /** 读取单行预览的行业标识上限；缺失或越界时回退默认值。 */
  public static int loadVisibleIndustryLimit() {
    return load().visibleIndustryLimit();
  }

  /** 读取每个经济市场展示的行业名称数；缺失或越界时回退默认值。 */
  public static int loadIndustryNamesPerMarketLimit() {
    return load().industryNamesPerMarketLimit();
  }

  /** 读取是否显示只读战役经济预览；缺失或不可读时回退默认值。 */
  public static boolean loadEconomyPreviewEnabled() {
    return load().showEconomyPreview();
  }

  /** 读取是否显示 NPC 参与者归因。 */
  public static boolean loadParticipantAttributionEnabled() {
    return load().showParticipantAttribution();
  }

  /** 读取玩家是否可访问诊断工作区。 */
  public static boolean loadDiagnosticsWorkspaceEnabled() {
    return load().showDiagnosticsWorkspace();
  }

  /** 读取初始终端工作区；历史 overview 别名折叠到交易页，非法值回退默认。 */
  public static WorkspaceId loadInitialWorkspace() {
    return load().initialWorkspace();
  }

  /** 读取 UI 运行日志开关。 */
  public static boolean loadUiLoggingEnabled() {
    return load().uiLoggingEnabled();
  }

  /** 读取 UI 详细日志开关。 */
  public static boolean loadUiLoggingDetailed() {
    return load().uiLoggingDetailed();
  }

  /** 读取开发者诊断模式；该模式会提升运行时阶段和异常堆栈的可见性。 */
  public static boolean loadDeveloperMode() {
    return load().developerMode();
  }

  /** 独立读取只读训练数据集采集开关；任何读取失败都回退关闭。 */
  public static boolean loadMarketDatasetRecordingEnabled() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject display = merged.optJSONObject(DISPLAY_SECTION);
      return display != null
          && display.optBoolean(
              MARKET_DATASET_RECORDING_KEY, DEFAULT_MARKET_DATASET_RECORDING_ENABLED);
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      LOG.warn(
          "[SXB][DATASET] Dataset recording setting could not be read; using disabled.", failure);
      return DEFAULT_MARKET_DATASET_RECORDING_ENABLED;
    }
  }
}
