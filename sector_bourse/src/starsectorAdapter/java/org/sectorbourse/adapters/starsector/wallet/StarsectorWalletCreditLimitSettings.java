/*
 * 职责：从共享设置读取玩家钱包的信用点上/下界策略。
 * 边界：非法或有歧义的配置回退安全默认值；本类只生成不可变额度策略，不读取或修改钱包。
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

  /** 读取额度策略；字段缺失或无效时启用扩展 64 位模式。 */
  public static WalletCreditLimitPolicyV1 load() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject wallet = merged.optJSONObject("wallet");
      JSONObject source = wallet == null ? merged : wallet;
      return WalletCreditLimitPolicyV1.fromExtendedBoolean(
          source.optBoolean(EXTEND_CREDIT_LIMIT_KEY, true));
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][WALLET] Credit-limit settings could not be read; "
              + "defaulting to extended mode.",
          failure);
      return WalletCreditLimitPolicyV1.extended();
    }
  }
}
