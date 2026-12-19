/*
 * 职责：读取多标的市场开关、最大 lane 和同步 tick 节奏。
 * 边界：设置逐字段校验并回退默认值；本类只生成配置，不创建 lane 或修改运行中市场。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;

/**
 * 读取玩家可见的多标的市场设置。
 *
 * <p>从合并后的 {@code settings.json} 生成带版本的运行时配置、同步 tick 节奏和有限流动性策略；每个字段 独立校验并在非法时回退安全默认值。它只读取配置，不创建
 * market lane、不热重载活动运行时。
 */
public final class StarsectorMarketRuntimeSettings {
  /** 各模组数据根下合并读取的设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 玩家可见的市场设置段。 */
  public static final String MARKET_SECTION = "market";

  /** 多标的行情总开关键。 */
  public static final String MULTI_INSTRUMENT_ENABLED_KEY = "multiInstrumentEnabled";

  /** 最大 instrument 数键。 */
  public static final String MAXIMUM_INSTRUMENT_COUNT_KEY = "maximumInstrumentCount";

  /** 每游戏日同步 tick 数键。 */
  public static final String TICKS_PER_DAY_KEY = "ticksPerDay";

  /** 单帧最多追赶 tick 数键。 */
  public static final String MAXIMUM_CATCH_UP_TICKS_PER_FRAME_KEY = "maximumCatchUpTicksPerFrame";

  /** 股票每手股数键。 */
  public static final String BOARD_LOT_SIZE_KEY = "boardLotSize";

  /** 缺失配置时启用多标的行情。 */
  public static final boolean DEFAULT_MULTI_INSTRUMENT_ENABLED = true;

  /** 缺失配置时的默认最大 lane 数。 */
  public static final int DEFAULT_MAXIMUM_INSTRUMENT_COUNT = 100;

  /** 缺失配置时的默认每游戏日 tick 数；当前产品只使用日频市场。 */
  public static final int DEFAULT_TICKS_PER_DAY = 1;

  /** 缺失配置时的默认单帧追赶上限。 */
  public static final int DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME = 4;

  /** 缺失配置时的默认每手股数。 */
  public static final long DEFAULT_BOARD_LOT_SIZE = 100L;

  private static final Logger LOG = Global.getLogger(StarsectorMarketRuntimeSettings.class);

  private StarsectorMarketRuntimeSettings() {}

  /** 为指定主标的读取运行时配置；缺失字段使用内部安全默认值。 */
  public static MarketRuntimeConfigurationV1 load(String primaryInstrumentId) {
    InstrumentScopeV1 scope = loadInstrumentScope();
    return new MarketRuntimeConfigurationV1(
        primaryInstrumentId,
        scope.multiInstrumentEnabled(),
        scope.maximumInstrumentCount(),
        true,
        false);
  }

  /** 读取与主标的无关的开局市场范围，供即将持久化的开局配置冻结。 */
  static InstrumentScopeV1 loadInstrumentScope() {
    boolean enabled = DEFAULT_MULTI_INSTRUMENT_ENABLED;
    int maximumInstrumentCount = DEFAULT_MAXIMUM_INSTRUMENT_COUNT;
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject market = merged.optJSONObject(MARKET_SECTION);
      JSONObject source = market == null ? merged : market;
      enabled = source.optBoolean(MULTI_INSTRUMENT_ENABLED_KEY, enabled);
      int configuredMaximum = source.optInt(MAXIMUM_INSTRUMENT_COUNT_KEY, maximumInstrumentCount);
      if (configuredMaximum >= 1
          && configuredMaximum <= MarketRuntimeConfigurationV1.MAX_SUPPORTED_INSTRUMENTS) {
        maximumInstrumentCount = configuredMaximum;
      } else {
        LOG.warn(
            "[SXB][MARKET] maximumInstrumentCount is outside [1, "
                + MarketRuntimeConfigurationV1.MAX_SUPPORTED_INSTRUMENTS
                + "]; using "
                + DEFAULT_MAXIMUM_INSTRUMENT_COUNT
                + ".");
      }
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][MARKET] Market runtime settings could not be read; using player defaults.",
          failure);
    }
    return new InstrumentScopeV1(enabled, maximumInstrumentCount);
  }

  /** 读取所有同步 lane 共用的每游戏日 tick 数；缺失或非法时回退默认值。 */
  public static int loadTicksPerDay() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject market = merged.optJSONObject(MARKET_SECTION);
      JSONObject source = market == null ? merged : market;
      int configured = source.optInt(TICKS_PER_DAY_KEY, DEFAULT_TICKS_PER_DAY);
      if (configured >= 1 && configured <= 4096) {
        return configured;
      }
      LOG.warn(
          "[SXB][MARKET] ticksPerDay is outside [1, 4096]; using " + DEFAULT_TICKS_PER_DAY + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][MARKET] ticksPerDay could not be read; using " + DEFAULT_TICKS_PER_DAY + ".",
          failure);
    }
    return DEFAULT_TICKS_PER_DAY;
  }

  /** 读取战役时钟单帧最多追赶的 tick 数；缺失或非法时回退默认值。 */
  public static int loadMaximumCatchUpTicksPerFrame() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject market = merged.optJSONObject(MARKET_SECTION);
      JSONObject source = market == null ? merged : market;
      int configured =
          source.optInt(
              MAXIMUM_CATCH_UP_TICKS_PER_FRAME_KEY, DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME);
      if (configured >= 1 && configured <= 32) {
        return configured;
      }
      LOG.warn(
          "[SXB][MARKET] maximumCatchUpTicksPerFrame is outside [1, 32]; using "
              + DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME
              + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][MARKET] maximumCatchUpTicksPerFrame could not be read; using "
              + DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME
              + ".",
          failure);
    }
    return DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME;
  }

  /** 读取股票每手股数；非法值回退默认 100 股。 */
  public static long loadBoardLotSize() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject market = merged.optJSONObject(MARKET_SECTION);
      JSONObject source = market == null ? merged : market;
      long configured = source.optLong(BOARD_LOT_SIZE_KEY, DEFAULT_BOARD_LOT_SIZE);
      if (configured >= 1L && configured <= 1_000_000L) {
        return configured;
      }
      LOG.warn(
          "[SXB][MARKET] boardLotSize is outside [1, 1000000]; using "
              + DEFAULT_BOARD_LOT_SIZE
              + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][MARKET] boardLotSize could not be read; using " + DEFAULT_BOARD_LOT_SIZE + ".",
          failure);
    }
    return DEFAULT_BOARD_LOT_SIZE;
  }

  /** 不含主标的身份的市场范围配置。 */
  static final class InstrumentScopeV1 {
    private final boolean multiInstrumentEnabled;
    private final int maximumInstrumentCount;

    private InstrumentScopeV1(boolean multiInstrumentEnabled, int maximumInstrumentCount) {
      this.multiInstrumentEnabled = multiInstrumentEnabled;
      this.maximumInstrumentCount = maximumInstrumentCount;
    }

    boolean multiInstrumentEnabled() {
      return multiInstrumentEnabled;
    }

    int maximumInstrumentCount() {
      return maximumInstrumentCount;
    }
  }
}
