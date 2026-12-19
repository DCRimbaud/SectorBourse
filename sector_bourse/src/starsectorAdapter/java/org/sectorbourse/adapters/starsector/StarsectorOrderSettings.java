/*
 * 职责：提供固定的现金订单费用、内部冲击预占和活动订单容量策略。
 * 边界：费用与执行模型不开放给玩家配置；本类不创建订单或直接修改预占。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;

/**
 * 读取玩家可见的现金订单预占和费用设置。
 *
 * <p>从合并后的 {@code settings.json} 生成不可变预占、费用和活动订单容量策略；每个非法字段独立回退， 金额进入 {@link Money}
 * 前做范围检查。本类只提供配置，不创建订单或预占。
 */
public final class StarsectorOrderSettings {
  /** 各模组数据根下合并读取的设置路径。 */
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  /** 玩家可见的订单设置段。 */
  public static final String ORDER_SECTION = "orders";

  /** 每账户允许的最大同时活动订单数。 */
  public static final String MAXIMUM_ACTIVE_ORDERS_KEY = "maximumActiveOrdersPerAccount";

  /** 设置缺失或非法时使用的稳定策略标识。 */
  public static final String POLICY_ID = "starsector-reservation-v1";

  /** 固定价格缓冲（基点）。 */
  public static final long FIXED_PRICE_BUFFER_BPS = 10L;

  /** 平方根冲击的最大预留缓冲（基点）。 */
  public static final long FIXED_IMPACT_BUFFER_BPS = 400L;

  /** 固定手续费率（基点）。 */
  public static final long FIXED_FEE_BPS = 10L;

  /** 默认最低手续费（整信用点）。 */
  public static final long FIXED_MINIMUM_FEE_CREDITS = 1L;

  private static final Logger LOG = Global.getLogger(StarsectorOrderSettings.class);

  private StarsectorOrderSettings() {}

  /** 返回固定不可变预占与费用策略。 */
  public static OrderReservationPolicyV1 load() {
    return defaults();
  }

  /** 读取活动订单容量策略；读取失败时回退旧版每账户默认值。 */
  public static OrderCapacityPolicyV1 loadCapacityPolicy() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject orders = merged.optJSONObject(ORDER_SECTION);
      JSONObject source = orders == null ? merged : orders;
      int configured =
          source.optInt(
              MAXIMUM_ACTIVE_ORDERS_KEY, OrderCapacityPolicyV1.DEFAULT_MAXIMUM_ACTIVE_ORDERS);
      if (configured >= 1 && configured <= OrderCapacityPolicyV1.MAX_SUPPORTED_ACTIVE_ORDERS) {
        return new OrderCapacityPolicyV1("starsector-order-capacity-v1", configured);
      }
      LOG.warn(
          "[SXB][ORDERS] "
              + MAXIMUM_ACTIVE_ORDERS_KEY
              + " is outside [1, "
              + OrderCapacityPolicyV1.MAX_SUPPORTED_ACTIVE_ORDERS
              + "]; using "
              + OrderCapacityPolicyV1.DEFAULT_MAXIMUM_ACTIVE_ORDERS
              + ".");
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][ORDERS] Order capacity settings could not be read; using the legacy default.",
          failure);
    }
    return OrderCapacityPolicyV1.defaults();
  }

  /** 设置无法读取时使用的保守订单策略。 */
  static OrderReservationPolicyV1 defaults() {
    return new OrderReservationPolicyV1(
        POLICY_ID,
        RateBps.ofBps(FIXED_PRICE_BUFFER_BPS),
        RateBps.ofBps(FIXED_IMPACT_BUFFER_BPS),
        RateBps.ofBps(FIXED_FEE_BPS),
        Money.ofCredits(FIXED_MINIMUM_FEE_CREDITS));
  }
}
