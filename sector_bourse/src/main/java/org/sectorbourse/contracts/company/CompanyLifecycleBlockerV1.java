// 阻止公司获得更宽松写入能力的稳定原因枚举，覆盖所有权、可见性、阈值、质量与工具状态等十四类阻塞。
// 取值参与状态哈希并按名称定序编码，只能追加新值，不得重命名或删除既有值。

package org.sectorbourse.contracts.company;

/** 阻止某公司获得限制较少的写入能力的稳定原因。 */
public enum CompanyLifecycleBlockerV1 {
  /** 至少一个覆盖市场为玩家所有。 */
  PLAYER_OWNED_MARKET,

  /** 至少一个覆盖市场是隐藏的、临时的或仅剧情的。 */
  NON_PUBLIC_MARKET,

  /** 至少一个源行业仍未分类。 */
  UNCLASSIFIED_INDUSTRY,

  /** 配置的完整观察窗口尚未达到。 */
  INSUFFICIENT_COMPLETE_WINDOW,

  /** 配置的经济流代理阈值尚未达到。 */
  INSUFFICIENT_ECONOMIC_FLOW,

  /** 配置的资产代理阈值尚未达到。 */
  INSUFFICIENT_ASSET_PROXY,

  /** 配置的行业覆盖阈值尚未达到。 */
  INSUFFICIENT_SECTOR_COVERAGE,

  /** 观察质量无效。 */
  QUALITY_NOT_VALID,

  /** 历史成熟度尚未成熟。 */
  HISTORY_NOT_MATURE,

  /** 所有权审查正在进行中。 */
  OWNERSHIP_REVIEW,

  /** 市场缺失或已过期。 */
  MARKET_MISSING,

  /** 该工具已暂停。 */
  INSTRUMENT_SUSPENDED,

  /** 该工具正在等待退市审查。 */
  DELIST_PENDING,

  /** 该工具已结算，无法自动恢复。 */
  SETTLED
}
