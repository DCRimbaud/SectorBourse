/*
 * 职责：枚举核心会话 runtime 的稳定逻辑组件身份。
 * 边界：枚举值用于身份映射和恢复组合，不得承载业务状态或改变组件所有权。
 */
package org.sectorbourse.bootstrap.runtime;

/** 单个核心会话 runtime 持有的稳定逻辑组件身份。 */
public enum SessionRuntimeComponentV1 {
  /** 已提交复式 ledger owner。 */
  LEDGER,

  /** atomic 与 staged ledger 发布适配器。 */
  LEDGER_STAGING,

  /** 已提交现金账户读模型。 */
  ACCOUNT_READ_MODEL,

  /** 已提交多头持仓 lot owner。 */
  POSITION_LOTS,

  /** 现金订单生命周期与预占 owner。 */
  CASH_ORDERS,

  /** 集成 Stage 3 fill 发布的 runtime。 */
  FILL_COMMITS,

  /** 基于 fill 市场状态的已提交报价投影。 */
  MARKET_QUOTES,

  /** 纯执行投影 planner。 */
  EXECUTION_PLANNER,

  /** 公开交易应用服务。 */
  TRADING_APPLICATION,

  /** 已提交 NPC 公司生命周期 owner。 */
  COMPANY_LIFECYCLE,

  /** 终止结算使用的窄 staged 生命周期适配器。 */
  TERMINATION_COMPANY_LIFECYCLE,

  /** 已提交终止事件证据 owner。 */
  TERMINATION_EVIDENCE
}
