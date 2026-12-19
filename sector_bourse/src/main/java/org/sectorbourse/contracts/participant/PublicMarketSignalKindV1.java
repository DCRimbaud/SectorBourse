/*
 * 文件职责：定义生产公开信号的有限来源类别，供参与者聚合和 UI 归因共享。
 * 边界：这里只描述游戏客观事实的类别，不表达“利好/利空”结论，也不依赖游戏 API。
 */
package org.sectorbourse.contracts.participant;

/** 可进入参与者模型的生产公开信号类别。 */
public enum PublicMarketSignalKindV1 {
  /** 市场稳定性、收入或经营状态出现可观察压力。 */
  MARKET_STRESS,

  /** 市场稳定性或经营状态从异常恢复。 */
  MARKET_RECOVERY,

  /** 工业停产、破坏或长期不可运转。 */
  INDUSTRY_DISRUPTION,

  /** 新建或升级后的工业开始稳定运转。 */
  INDUSTRY_ONLINE,

  /** 工业升级完成或有效产能等级上升。 */
  INDUSTRY_UPGRADED,

  /** 工业被移除、关闭或长期退出生产。 */
  INDUSTRY_OFFLINE,

  /** 商品供给缺口上升。 */
  COMMODITY_DEFICIT,

  /** 商品过剩或库存压力上升。 */
  COMMODITY_EXCESS,

  /** 游戏 Campaign Event 明确指向该市场或相关商品。 */
  CAMPAIGN_EVENT,

  /** 势力敌对或关系变化提高当地风险。 */
  FACTION_HOSTILITY,

  /** 新殖民地或新经济市场进入可观察状态。 */
  COLONY_ESTABLISHED,

  /** 殖民地或经济市场退出、被摧毁或失去可交易存在。 */
  COLONY_LOST,

  /** 市场规模或综合承载能力上升。 */
  MARKET_UPGRADED,

  /** 市场规模或综合承载能力下降。 */
  MARKET_DOWNGRADED,

  /** 新增或启用了空间站、港口等关键设施。 */
  STATION_ADDED,

  /** 关键空间站、港口或类似设施被移除或失效。 */
  STATION_REMOVED,

  /** 星门达到可用状态或相关网络连通性提升。 */
  GATEWAY_OPENED,

  /** 地貌改造、环境条件改善或行星承载能力提高。 */
  TERRAFORMING_COMPLETED
}
