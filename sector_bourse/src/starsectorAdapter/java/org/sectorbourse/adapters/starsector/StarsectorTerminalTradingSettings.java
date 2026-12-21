/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射终端默认交易设置 DTO。
 * 边界：只读取宿主设置文本并构造 DTO，不决定金额、数量、杠杆、有效期或止损默认值及范围。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.TerminalTradingPolicyV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;

/** 玩家终端交易默认值的 Starsector 宿主投影。 */
public final class StarsectorTerminalTradingSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorTerminalTradingSettings.class);

  private StarsectorTerminalTradingSettings() {}

  /** 读取玩家交易默认值。 */
  public static TerminalTradingSettingsV1 load() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][TRADING] Terminal trading settings could not be read; using Rust defaults.",
          failure);
    }
    TerminalTradingPolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveTerminalTrading(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][TRADING] " + warning);
    }
    return policy.settings();
  }
}
