/*
 * 职责：读取终端钱包金额、数量快捷值、保证金多头与做空开关、DAY/GTC 和止损/保护距离默认值。
 * 边界：每项独立校验并回退默认设置；本类不修改终端、订单或钱包状态。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;

/**
 * 从共享模组设置读取玩家终端交易默认值。
 *
 * <p>负责钱包默认金额、数量快捷值、保证金多头与做空开关、DAY/GTC 和止损/保护距离；每项独立校验并在非法时回退 {@link
 * TerminalTradingSettingsV1#defaults()}。本类只生成不可变显示/下单默认值，不修改终端或业务状态。
 */
public final class StarsectorTerminalTradingSettings {
  /** 各模组数据根下合并读取的设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 玩家可见的交易默认值段。 */
  public static final String TRADING_SECTION = "trading";

  /** 默认钱包存款金额键，单位整信用点。 */
  public static final String WALLET_DEPOSIT_CREDITS_KEY = "walletDepositCredits";

  /** 默认钱包取款金额键，单位整信用点。 */
  public static final String WALLET_WITHDRAWAL_CREDITS_KEY = "walletWithdrawalCredits";

  /** 主数量快捷值键。 */
  public static final String PRIMARY_ORDER_QUANTITY_KEY = "primaryOrderQuantity";

  /** 次数量快捷值键。 */
  public static final String SECONDARY_ORDER_QUANTITY_KEY = "secondaryOrderQuantity";

  /** 是否允许保证金多头票据的玩家开关。 */
  public static final String MARGIN_LONG_ENABLED_KEY = "marginLongEnabled";

  /** 是否允许建立新借券空头的玩家开关。 */
  public static final String SHORT_SELLING_ENABLED_KEY = "shortSellingEnabled";

  /** 玩家配置的最大保证金杠杆，单位倍数。 */
  public static final String MAXIMUM_LEVERAGE_KEY = "maximumLeverage";

  /** 默认 DAY/GTC 键。 */
  public static final String DEFAULT_TIME_IN_FORCE_KEY = "defaultTimeInForce";

  /** 止损触发距离键，单位百分点。 */
  public static final String STOP_LOSS_PERCENT_KEY = "stopLossPercent";

  /** 止损保护距离键，单位百分点。 */
  public static final String STOP_PROTECTION_PERCENT_KEY = "stopProtectionPercent";

  private static final Logger LOG = Global.getLogger(StarsectorTerminalTradingSettings.class);

  private StarsectorTerminalTradingSettings() {}

  /** 读取玩家交易默认值；每个非法字段独立回退默认值。 */
  public static TerminalTradingSettingsV1 load() {
    TerminalTradingSettingsV1 defaults = TerminalTradingSettingsV1.defaults();
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject trading = merged.optJSONObject(TRADING_SECTION);
      JSONObject source = trading == null ? merged : trading;
      long deposit =
          positiveCreditOr(source, WALLET_DEPOSIT_CREDITS_KEY, defaults.walletDepositCredits());
      long withdrawal =
          positiveCreditOr(
              source, WALLET_WITHDRAWAL_CREDITS_KEY, defaults.walletWithdrawalCredits());
      long primary =
          boundedQuantityOr(source, PRIMARY_ORDER_QUANTITY_KEY, defaults.primaryOrderQuantity());
      long secondary =
          boundedQuantityOr(
              source, SECONDARY_ORDER_QUANTITY_KEY, defaults.secondaryOrderQuantity());
      boolean marginLongEnabled =
          source.optBoolean(MARGIN_LONG_ENABLED_KEY, defaults.marginLongEnabled());
      boolean shortSellingEnabled =
          source.optBoolean(SHORT_SELLING_ENABLED_KEY, defaults.shortSellingEnabled());
      int maximumMarginLeverageHalfUnits =
          leverageOr(source, MAXIMUM_LEVERAGE_KEY, defaults.maximumMarginLeverageHalfUnits());
      TimeInForce timeInForce = timeInForceOr(source, defaults.defaultTimeInForce());
      RateBps stopLoss =
          percentOr(source, STOP_LOSS_PERCENT_KEY, defaults.stopTriggerDiscountBps(), false);
      RateBps protection =
          percentOr(source, STOP_PROTECTION_PERCENT_KEY, defaults.stopProtectionBps(), true);
      return new TerminalTradingSettingsV1(
          deposit,
          withdrawal,
          primary,
          secondary,
          marginLongEnabled,
          shortSellingEnabled,
          maximumMarginLeverageHalfUnits,
          timeInForce,
          stopLoss,
          protection);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][TRADING] Terminal trading settings could not be read; using player defaults.",
          failure);
      return defaults;
    }
  }

  private static long positiveCreditOr(JSONObject source, String key, long fallback) {
    long value = source.optLong(key, fallback);
    return value > 0L && value <= Money.MAX_WHOLE_CREDITS ? value : invalidLong(key, fallback);
  }

  private static long boundedQuantityOr(JSONObject source, String key, long fallback) {
    long value = source.optLong(key, fallback);
    return value > 0L && value <= TerminalTradingSettingsV1.MAX_ORDER_QUANTITY
        ? value
        : invalidLong(key, fallback);
  }

  private static long invalidLong(String key, long fallback) {
    LOG.warn("[SXB][TRADING] Invalid " + key + "; using " + fallback + ".");
    return fallback;
  }

  private static TimeInForce timeInForceOr(JSONObject source, TimeInForce fallback) {
    String value = source.optString(DEFAULT_TIME_IN_FORCE_KEY, fallback.name());
    try {
      return TimeInForce.valueOf(value.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException exception) {
      LOG.warn("[SXB][TRADING] Invalid defaultTimeInForce; using " + fallback.name() + ".");
      return fallback;
    }
  }

  private static int leverageOr(JSONObject source, String key, int fallback) {
    double configured = source.optDouble(key, Double.NaN);
    if (Double.isNaN(configured)) {
      return fallback;
    }
    try {
      int halfUnits =
          BigDecimal.valueOf(configured)
              .multiply(BigDecimal.valueOf(MarginLeverageV1.HALF_UNITS_PER_TURN))
              .setScale(0, RoundingMode.HALF_UP)
              .intValueExact();
      return halfUnits >= MarginLeverageV1.MIN_HALF_UNITS
              && halfUnits <= MarginLeverageV1.MAX_HALF_UNITS
          ? halfUnits
          : invalidLeverage(key, fallback);
    } catch (ArithmeticException exception) {
      return invalidLeverage(key, fallback);
    }
  }

  private static int invalidLeverage(String key, int fallback) {
    LOG.warn("[SXB][TRADING] Invalid " + key + "; using half-units " + fallback + ".");
    return fallback;
  }

  private static RateBps percentOr(
      JSONObject source, String key, RateBps fallback, boolean allowZero) {
    double configured = source.optDouble(key, Double.NaN);
    if (Double.isNaN(configured)) {
      return fallback;
    }
    try {
      long minorUnits =
          BigDecimal.valueOf(configured)
              .multiply(BigDecimal.valueOf(1_000_000L))
              .setScale(0, RoundingMode.HALF_UP)
              .longValueExact();
      boolean valid =
          allowZero
              ? minorUnits >= 0L && minorUnits <= RateBps.RATIO_DENOMINATOR
              : minorUnits > 0L && minorUnits < RateBps.RATIO_DENOMINATOR;
      return valid ? RateBps.ofMinorUnits(minorUnits) : invalidPercent(key, fallback);
    } catch (ArithmeticException exception) {
      return invalidPercent(key, fallback);
    }
  }

  private static RateBps invalidPercent(String key, RateBps fallback) {
    LOG.warn("[SXB][TRADING] Invalid " + key + "; using " + fallback.minorUnits() + " raw bps.");
    return fallback;
  }
}
