/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射现金订单预占与活跃订单容量策略。
 * 边界：只读取宿主设置文本并构造 DTO，不决定固定费用、冲击缓冲、容量默认或容量范围。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.OrderPolicyV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;

/** 现金订单预占与容量策略的 Starsector 宿主投影。 */
public final class StarsectorOrderSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorOrderSettings.class);

  private StarsectorOrderSettings() {}

  /** 返回固定不可变预占与费用策略。 */
  public static OrderReservationPolicyV1 load() {
    return resolvePolicy().reservationPolicy();
  }

  /** 读取活动订单容量策略。 */
  public static OrderCapacityPolicyV1 loadCapacityPolicy() {
    return resolvePolicy().capacityPolicy();
  }

  private static OrderPolicyV1 resolvePolicy() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][ORDERS] Order settings could not be read; using Rust defaults.", failure);
    }
    OrderPolicyV1 policy = StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveOrder(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][ORDERS] " + warning);
    }
    return policy;
  }
}
