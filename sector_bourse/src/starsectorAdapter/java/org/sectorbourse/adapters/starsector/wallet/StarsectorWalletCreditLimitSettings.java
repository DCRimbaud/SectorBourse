/*
 * 职责：从共享设置提取原始钱包额度开关并转发给 Rust ABI127。
 * 边界：只读取 LunaLib 合并配置与严格解析 DTO，不决定默认值、上限或余额准入公式。
 */
package org.sectorbourse.adapters.starsector.wallet;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;

/** 读取可编辑的 Sector Bourse 钱包额度兼容开关。 */
public final class StarsectorWalletCreditLimitSettings {
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  public static final String EXTEND_CREDIT_LIMIT_KEY = "extendCreditLimitTo64Bit";

  private static final Logger LOG = Global.getLogger(StarsectorWalletCreditLimitSettings.class);

  private StarsectorWalletCreditLimitSettings() {}

  /** 读取额度策略；配置缺失或类型无效时由 Rust 选择扩展 64 位默认策略。 */
  public static WalletCreditLimitPolicyV1 load() {
    JSONObject merged;
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH);
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][WALLET] Credit-limit settings could not be read; "
              + "requesting the Rust default policy.",
          failure);
      merged = new JSONObject();
    }
    return StarsectorWalletCreditLimitPolicyProjectionV1.INSTANCE.resolve(merged.toString());
  }
}
