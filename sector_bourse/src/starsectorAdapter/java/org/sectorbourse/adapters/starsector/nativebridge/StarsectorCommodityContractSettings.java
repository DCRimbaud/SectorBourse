/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射商品合约开关与 typed 策略。
 * 边界：只读取宿主设置文本并返回 Rust 生成的策略表，不决定周期、结算窗口、乘数或策略标识。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CommodityContractPolicyV1;

/** 商品合约设置到 Rust 冻结策略的 Starsector 宿主投影。 */
public final class StarsectorCommodityContractSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorCommodityContractSettings.class);

  private StarsectorCommodityContractSettings() {}

  /** 返回玩家是否启用商品现金结算合约。 */
  public static boolean enabled() {
    return resolvePolicy().enabled();
  }

  /** 返回 Rust 生成的 typed 商品合约策略。 */
  public static sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T loadPolicy() {
    return resolvePolicy().policy();
  }

  private static CommodityContractPolicyV1 resolvePolicy() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][CONTRACT] Commodity contract settings could not be read; using Rust defaults.",
          failure);
    }
    CommodityContractPolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCommodityContract(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][CONTRACT] " + warning);
    }
    return policy;
  }
}
