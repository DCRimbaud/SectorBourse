/*
 * 职责：从共享 JSON 与外部玩家设置读取公司中英文显示名覆盖表。
 * 输入/输出：无参数输入；输出不可变显示名解析器，读取失败时返回空覆盖。
 * 失败语义：配置缺失、JSON 损坏或字段类型异常只降级为空覆盖，不阻断终端和存档。
 * 生命周期：交易终端每次打开时重新加载；LunaSettingsBridge 的缓存失效由终端入口统一触发。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.adapters.starsector.settings;

import org.json.JSONObject;
import org.sectorbourse.contracts.company.CompanyDisplayNameOverridesV1;

/** 读取公司名称覆盖字段。 */
public final class CompanyDisplayNameSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final String COMPANY_SECTION = "company";
  private static final String ZH_KEY = "displayNameOverridesZh";
  private static final String EN_KEY = "displayNameOverridesEn";

  private CompanyDisplayNameSettings() {}

  /** 读取当前合并设置；任何失败都返回空覆盖。 */
  public static CompanyDisplayNameOverridesV1 load() {
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject company = merged.optJSONObject(COMPANY_SECTION);
      if (company == null) {
        return CompanyDisplayNameOverridesV1.parse("", "");
      }
      return CompanyDisplayNameOverridesV1.parse(
          company.optString(ZH_KEY, ""), company.optString(EN_KEY, ""));
    } catch (Exception | LinkageError failure) {
      return CompanyDisplayNameOverridesV1.parse("", "");
    }
  }
}
