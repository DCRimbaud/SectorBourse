/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射产品指数生成策略 DTO。
 * 边界：只读取宿主设置文本并构造 DTO，不决定开关默认值、成分数或软预算范围。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.ProductIndexPolicyV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;

/** 产品指数生成策略的 Starsector 宿主投影。 */
public final class StarsectorProductIndexSettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorProductIndexSettings.class);

  private StarsectorProductIndexSettings() {}

  /** 读取产品指数生成策略。 */
  public static ProductIndexDefinitionPolicyV1 loadPolicy() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn(
          "[SXB][INDEX] Product index settings could not be read; using Rust defaults.", failure);
    }
    ProductIndexPolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveProductIndex(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][INDEX] " + warning);
    }
    return policy.policy();
  }
}
