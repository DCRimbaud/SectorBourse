/*
 * 职责：读取商品合约总开关、周期、结算窗口和乘数，并生成 ABI25 canonical 策略 JSON。
 * 边界：非法或互相冲突的字段整体回退默认策略；策略只影响当前主力合约派生，不修改旧持仓或历史合约。
 * 最近修改：2026-12-08 21:19:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import com.fs.starfarer.api.Global;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;

/** 商品合约玩家设置到原生策略请求的只读映射。 */
public final class StarsectorCommodityContractSettings {
  /** 共享模组设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 商品合约设置段。 */
  public static final String SECTION = "contracts";

  /** 是否向玩家暴露商品现金结算合约。 */
  public static final String ENABLED_KEY = "commodityContractsEnabled";

  /** 合约周期长度。 */
  public static final String CYCLE_GAME_DAYS_KEY = "commodityContractCycleGameDays";

  /** 到期前停止新开仓的窗口。 */
  public static final String SETTLEMENT_WINDOW_GAME_DAYS_KEY =
      "commodityContractSettlementWindowGameDays";

  /** 每张合约数量乘数。 */
  public static final String MULTIPLIER_UNITS_KEY = "commodityContractMultiplierUnits";

  private static final String POLICY_ID = "commodity-contract-v1";
  private static final String MARGIN_POLICY_ID = "commodity-margin-v1";
  private static final int DEFAULT_CYCLE_GAME_DAYS = 30;
  private static final int DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS = 2;
  private static final int DEFAULT_MULTIPLIER_UNITS = 100;
  private static final int MINIMUM_CYCLE_GAME_DAYS = 7;
  private static final int MAXIMUM_CYCLE_GAME_DAYS = 365;
  private static final int MINIMUM_SETTLEMENT_WINDOW_GAME_DAYS = 1;
  private static final int MAXIMUM_SETTLEMENT_WINDOW_GAME_DAYS = 30;
  private static final int MINIMUM_MULTIPLIER_UNITS = 1;
  private static final int MAXIMUM_MULTIPLIER_UNITS = 1_000_000;
  private static final Logger LOG = Global.getLogger(StarsectorCommodityContractSettings.class);

  private StarsectorCommodityContractSettings() {}

  /** 返回玩家是否启用商品现金结算合约；读取失败时保持启用。 */
  public static boolean enabled() {
    try {
      JSONObject source = source();
      return source.optBoolean(ENABLED_KEY, true);
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][CONTRACT] Commodity contract enabled setting could not be read.", failure);
      return true;
    }
  }

  /**
   * 生成 ABI25 严格 canonical 商品合约策略。
   *
   * @return 字段顺序固定的策略 JSON
   */
  public static String loadPolicyJson() {
    try {
      JSONObject source = source();
      int cycle =
          boundedInt(
              source,
              CYCLE_GAME_DAYS_KEY,
              DEFAULT_CYCLE_GAME_DAYS,
              MINIMUM_CYCLE_GAME_DAYS,
              MAXIMUM_CYCLE_GAME_DAYS);
      int settlementWindow =
          boundedInt(
              source,
              SETTLEMENT_WINDOW_GAME_DAYS_KEY,
              DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS,
              MINIMUM_SETTLEMENT_WINDOW_GAME_DAYS,
              MAXIMUM_SETTLEMENT_WINDOW_GAME_DAYS);
      int multiplier =
          boundedInt(
              source,
              MULTIPLIER_UNITS_KEY,
              DEFAULT_MULTIPLIER_UNITS,
              MINIMUM_MULTIPLIER_UNITS,
              MAXIMUM_MULTIPLIER_UNITS);
      if (settlementWindow >= cycle) {
        LOG.warn(
            "[SXB][CONTRACT] Settlement window must be shorter than the contract cycle; "
                + "using defaults.");
        cycle = DEFAULT_CYCLE_GAME_DAYS;
        settlementWindow = DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS;
      }
      Map<String, Object> policy = new LinkedHashMap<String, Object>();
      policy.put("policyId", POLICY_ID);
      policy.put("cycleGameDays", Integer.valueOf(cycle));
      policy.put("settlementWindowGameDays", Integer.valueOf(settlementWindow));
      policy.put("multiplierUnits", Integer.valueOf(multiplier));
      policy.put("marginPolicyId", MARGIN_POLICY_ID);
      return LiveRuntimeClientV1.JsonWrite.write(policy);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CONTRACT] Commodity contract settings could not be read; using defaults.",
          failure);
      return defaultPolicyJson();
    }
  }

  private static JSONObject source() throws Exception {
    JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
    JSONObject contracts = merged.optJSONObject(SECTION);
    return contracts == null ? merged : contracts;
  }

  private static int boundedInt(
      JSONObject source, String key, int defaultValue, int minimum, int maximum) {
    int value = source.optInt(key, defaultValue);
    if (value >= minimum && value <= maximum) {
      return value;
    }
    LOG.warn(
        "[SXB][CONTRACT] "
            + key
            + " is outside ["
            + minimum
            + ", "
            + maximum
            + "]; using "
            + defaultValue
            + ".");
    return defaultValue;
  }

  private static String defaultPolicyJson() {
    Map<String, Object> policy = new LinkedHashMap<String, Object>();
    policy.put("policyId", POLICY_ID);
    policy.put("cycleGameDays", Integer.valueOf(DEFAULT_CYCLE_GAME_DAYS));
    policy.put("settlementWindowGameDays", Integer.valueOf(DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS));
    policy.put("multiplierUnits", Integer.valueOf(DEFAULT_MULTIPLIER_UNITS));
    policy.put("marginPolicyId", MARGIN_POLICY_ID);
    return LiveRuntimeClientV1.JsonWrite.write(policy);
  }
}
