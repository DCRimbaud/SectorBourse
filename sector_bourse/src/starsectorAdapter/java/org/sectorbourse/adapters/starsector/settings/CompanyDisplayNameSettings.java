/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射中英文公司显示名覆盖表。
 * 边界：只读取宿主设置文本、调用投影并构造只读 DTO，不解析覆盖文本或校验覆盖键。
 * 失败语义：设置读取失败时向 Rust 提交空对象并返回空覆盖；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector.settings;

import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CompanyDisplayNamePolicyV1;
import org.sectorbourse.contracts.company.CompanyDisplayNameOverridesV1;

/** 读取公司显示名覆盖字段的宿主投影。 */
public final class CompanyDisplayNameSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";

  private CompanyDisplayNameSettings() {}

  /** 读取当前合并设置并返回 Rust 已校验的中英文覆盖表。 */
  public static CompanyDisplayNameOverridesV1 load() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      merged = "{}";
    }
    CompanyDisplayNamePolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCompanyDisplayNames(merged);
    return CompanyDisplayNameOverridesV1.ofCanonicalMaps(policy.chinese(), policy.english());
  }
}
