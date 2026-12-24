/*
 * 职责：读取合并模组设置并转发给无状态 Rust ABI129，映射公司投影、bootstrap 股本、估值政策与回退价格。
 * 边界：只读取宿主设置文本并构造既有 DTO，不决定默认值、范围、策略版本或政策哈希。
 * 失败语义：设置读取失败时向 Rust 提交空对象并使用 Rust 默认策略；Rust 拒绝或协议畸形 fail-closed。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorPlayerSettingsPolicyProjectionV1.CompanyPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;

/** 公司纳入、bootstrap 与估值设置的 Starsector 宿主投影。 */
public final class StarsectorCompanySettings {
  private static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  private static final Logger LOG = Global.getLogger(StarsectorCompanySettings.class);

  private StarsectorCompanySettings() {}

  /** 读取 NPC 公司投影资格策略。 */
  public static EconomyCompanyProjectionPolicyV1 loadProjectionPolicy() {
    return resolvePolicy().projectionPolicy();
  }

  /** 读取新游戏和下一日股权计划共用的有界 bootstrap 股本数。 */
  public static long loadBootstrapSharesOutstanding() {
    return resolvePolicy().bootstrapSharesOutstandingUnits();
  }

  /** 读取 fresh bootstrap 与下一日规划共用的模型市值政策。 */
  public static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T loadBootstrapValuationPolicy() {
    return resolvePolicy().valuationPolicy();
  }

  /** 读取冷启动估值无可用 mark 时使用的正数定点回退价格。 */
  public static Price loadBootstrapFallbackPrice() {
    return resolvePolicy().bootstrapFallbackPrice();
  }

  private static CompanyPolicyV1 resolvePolicy() {
    String merged = "{}";
    try {
      merged = LunaSettingsBridge.load(SETTINGS_PATH).toString();
    } catch (Exception | LinkageError failure) {
      LOG.warn("[SXB][COMPANY] Company settings could not be read; using Rust defaults.", failure);
    }
    CompanyPolicyV1 policy =
        StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCompany(merged);
    for (String warning : policy.warnings()) {
      LOG.warn("[SXB][COMPANY] " + warning);
    }
    return policy;
  }
}
