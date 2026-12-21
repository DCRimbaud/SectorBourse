/*
 * 职责：从合并设置读取 NPC 公司纳入策略、bootstrap 股本和无 mark 回退价格。
 * 边界：非法字段逐项回退安全默认值；本类不热重载活动运行时，也不修改配置文件。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorNpcEquityBootstrapClientV1;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;

/**
 * 从共享模组设置文件读取玩家可见的 NPC 公司纳入策略。
 *
 * <p>读取合并后的 {@code settings.json}；公司资格字段逐项回退到保守默认值，bootstrap 股本和回退价格必须
 * 位于有界正数范围。设置只影响新游戏和下一日股权规划，本类不热重载活动运行时，也不修改配置文件。
 */
public final class StarsectorCompanySettings {
  /** 各模组数据根下合并读取的设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 玩家可见的公司设置段。 */
  public static final String COMPANY_SECTION = "company";

  /** 是否允许玩家拥有的市场对应公司入选。 */
  public static final String INCLUDE_PLAYER_OWNED_KEY = "includePlayerOwned";

  /** 是否允许非运转市场对应公司入选。 */
  public static final String INCLUDE_NON_FUNCTIONAL_KEY = "includeNonFunctional";

  /** 是否允许正在建设的市场对应公司入选。 */
  public static final String INCLUDE_BUILDING_KEY = "includeBuilding";

  /** 是否允许正在升级的市场对应公司入选。 */
  public static final String INCLUDE_UPGRADING_KEY = "includeUpgrading";

  /** 新游戏与下一日共用 bootstrap 股本键。 */
  public static final String BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS_KEY =
      "bootstrapSharesOutstandingBillions";

  /** 旧版按绝对股数保存的兼容键。 */
  public static final String BOOTSTRAP_SHARES_OUTSTANDING_KEY = "bootstrapSharesOutstanding";

  /** 模型 bootstrap 市值下限，单位为十亿信用点。 */
  public static final String BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS_KEY =
      "bootstrapMinimumMarketCapBillions";

  /** 模型 bootstrap 市值上限，单位为十亿信用点。 */
  public static final String BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS_KEY =
      "bootstrapMaximumMarketCapBillions";

  /** 无可用 mark 时的定点回退价格键。 */
  public static final String BOOTSTRAP_FALLBACK_PRICE_CREDITS_KEY = "bootstrapFallbackPriceCredits";

  private static final String POLICY_VERSION = "npc-equity-operating-company-starsector-v2";
  private static final double DEFAULT_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS = 0.01d;
  private static final double MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS = 0.000001d;
  private static final double MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS = 1_000.0d;
  private static final long MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING = 1_000L;
  private static final long MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING = 1_000_000_000_000L;
  private static final double DEFAULT_BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS = 6.3d;
  private static final double DEFAULT_BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS = 20.0d;
  private static final double MINIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS = 0.1d;
  private static final double MAXIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS = 1_000_000.0d;
  private static final double DEFAULT_BOOTSTRAP_FALLBACK_PRICE_CREDITS = 1_000.0d;
  private static final double MINIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS = 0.0001d;
  private static final double MAXIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS = 100_000_000.0d;
  private static final Logger LOG = Global.getLogger(StarsectorCompanySettings.class);

  private StarsectorCompanySettings() {}

  /** 读取公司投影策略；缺失或非法字段分别回退到保守默认值。 */
  public static EconomyCompanyProjectionPolicyV1 loadProjectionPolicy() {
    EconomyCompanyProjectionPolicyV1 defaults = EconomyCompanyProjectionPolicyV1.defaultPolicy();
    boolean includePlayerOwned;
    boolean includeNonFunctional;
    boolean includeBuilding;
    boolean includeUpgrading;
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject company = merged.optJSONObject(COMPANY_SECTION);
      JSONObject source = company == null ? merged : company;
      includePlayerOwned = source.optBoolean(INCLUDE_PLAYER_OWNED_KEY, defaults.allowPlayerOwned());
      includeNonFunctional =
          source.optBoolean(INCLUDE_NON_FUNCTIONAL_KEY, defaults.allowNonFunctional());
      includeBuilding = source.optBoolean(INCLUDE_BUILDING_KEY, defaults.allowBuilding());
      includeUpgrading = source.optBoolean(INCLUDE_UPGRADING_KEY, defaults.allowUpgrading());
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][COMPANY] Company settings could not be read; using conservative defaults.",
          failure);
      return defaults;
    }
    return StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE.canonicalPolicy(
        POLICY_VERSION,
        defaults.eligibleRoles(),
        defaults.eligibleKinds(),
        includePlayerOwned,
        includeNonFunctional,
        includeBuilding,
        includeUpgrading);
  }

  /** 读取新游戏和下一日股权计划共用的有界 bootstrap 股本数。 */
  public static long loadBootstrapSharesOutstanding() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject company = merged.optJSONObject(COMPANY_SECTION);
      JSONObject source = company == null ? merged : company;
      if (source.has(BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS_KEY)) {
        double configuredBillions =
            source.optDouble(BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS_KEY, Double.NaN);
        if (Double.isFinite(configuredBillions)
            && configuredBillions >= MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS
            && configuredBillions <= MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS) {
          return toBootstrapShareUnits(configuredBillions);
        }
        LOG.warn(
            "[SXB][COMPANY] "
                + BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS_KEY
                + " is outside ["
                + MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS
                + ", "
                + MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS
                + "]; using the default.");
        return defaultBootstrapSharesOutstanding();
      }
      long legacyConfigured = source.optLong(BOOTSTRAP_SHARES_OUTSTANDING_KEY, Long.MIN_VALUE);
      if (legacyConfigured >= MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING
          && legacyConfigured <= MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING) {
        return legacyConfigured;
      }
      LOG.warn(
          "[SXB][COMPANY] "
              + BOOTSTRAP_SHARES_OUTSTANDING_KEY
              + " is outside ["
              + MINIMUM_BOOTSTRAP_SHARES_OUTSTANDING
              + ", "
              + MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING
              + "]; using "
              + defaultBootstrapSharesOutstanding()
              + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][COMPANY] Bootstrap share setting could not be read; using the default.", failure);
    }
    return defaultBootstrapSharesOutstanding();
  }

  /** 读取 fresh bootstrap 与下一日规划共用的模型市值政策。 */
  public static NpcEquityBootstrapValuationPolicyV1 loadBootstrapValuationPolicy() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject company = merged.optJSONObject(COMPANY_SECTION);
      JSONObject source = company == null ? merged : company;
      double minimumBillions =
          source.optDouble(
              BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS_KEY,
              DEFAULT_BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS);
      double maximumBillions =
          source.optDouble(
              BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS_KEY,
              DEFAULT_BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS);
      if (validMarketCapBillions(minimumBillions)
          && validMarketCapBillions(maximumBillions)
          && maximumBillions >= minimumBillions) {
        return StarsectorNpcEquityBootstrapClientV1.INSTANCE.valuationPolicy(
            toWholeCredits(minimumBillions), toWholeCredits(maximumBillions));
      }
      LOG.warn(
          "[SXB][COMPANY] "
              + BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS_KEY
              + "/"
              + BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS_KEY
              + " must be finite, ordered, and within ["
              + MINIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS
              + ", "
              + MAXIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS
              + "]; using the default market-cap policy.");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][COMPANY] Bootstrap valuation policy could not be read; using the default.",
          failure);
    }
    return StarsectorNpcEquityBootstrapClientV1.INSTANCE.valuationPolicy(
        toWholeCredits(DEFAULT_BOOTSTRAP_MINIMUM_MARKET_CAP_BILLIONS),
        toWholeCredits(DEFAULT_BOOTSTRAP_MAXIMUM_MARKET_CAP_BILLIONS));
  }

  /** 读取冷启动估值无可用 mark 时使用的正数定点回退价格。 */
  public static Price loadBootstrapFallbackPrice() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject company = merged.optJSONObject(COMPANY_SECTION);
      JSONObject source = company == null ? merged : company;
      double configured =
          source.optDouble(
              BOOTSTRAP_FALLBACK_PRICE_CREDITS_KEY, DEFAULT_BOOTSTRAP_FALLBACK_PRICE_CREDITS);
      if (Double.isFinite(configured)
          && configured >= MINIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS
          && configured <= MAXIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS) {
        long raw =
            BigDecimal.valueOf(configured)
                .movePointRight(4)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
        if (raw > 0L) {
          return Price.ofRaw(raw);
        }
      }
      LOG.warn(
          "[SXB][COMPANY] "
              + BOOTSTRAP_FALLBACK_PRICE_CREDITS_KEY
              + " is outside ["
              + MINIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS
              + ", "
              + MAXIMUM_BOOTSTRAP_FALLBACK_PRICE_CREDITS
              + "]; using "
              + DEFAULT_BOOTSTRAP_FALLBACK_PRICE_CREDITS
              + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][COMPANY] Bootstrap fallback price could not be read; using the default.", failure);
    }
    return Price.ofRaw(10_000_000L);
  }

  private static boolean validMarketCapBillions(double value) {
    return Double.isFinite(value)
        && value >= MINIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS
        && value <= MAXIMUM_BOOTSTRAP_MARKET_CAP_BILLIONS;
  }

  private static long toWholeCredits(double billions) {
    return BigDecimal.valueOf(billions)
        .movePointRight(9)
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact();
  }

  private static long toBootstrapShareUnits(double billions) {
    return BigDecimal.valueOf(billions)
        .movePointRight(9)
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact();
  }

  private static long defaultBootstrapSharesOutstanding() {
    return toBootstrapShareUnits(DEFAULT_BOOTSTRAP_SHARES_OUTSTANDING_BILLIONS);
  }
}
