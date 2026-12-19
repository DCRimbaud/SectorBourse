// 公司生命周期事件与结果共用的稳定原因码，覆盖注册、上市、观察更新、所有权审查、市场缺失/墓碑/重生/替换、环境重置、工具停牌退市结算、策略变更等。
// 不变量：原因码名称是持久化与跨版本契约的一部分，只能追加新值，禁止重命名或删除，否则历史事件反序列化失败。
// IDEMPOTENCY_CONFLICT 与 INVALID_OBSERVATION 专用于拒绝/冲突结果，不作为事件原因发布。

package org.sectorbourse.contracts.company;

/** 附加到仅追加的公司生命周期事件和结果的稳定原因。 */
public enum CompanyLifecycleReasonCodeV1 {
  /** 新的公司候选对象已注册。 */
  COMPANY_REGISTERED,

  /** 公司达到上市资格。 */
  COMPANY_LISTED,

  /** 已提交的观察改变了非终态的公司证据。 */
  OBSERVATION_UPDATED,

  /** 观察质量下降。 */
  QUALITY_DEGRADED,

  /** 历史成熟度推进。 */
  HISTORY_ADVANCED,

  /** 所有权变更并进入审查。 */
  OWNERSHIP_REVIEW_STARTED,

  /** 稳定的所有权审查窗口解决了该审查。 */
  OWNERSHIP_REVIEW_RESOLVED,

  /** 缺失的市场进入非最终候选状态。 */
  MARKET_MISSING_CANDIDATE,

  /** 完整的缺失窗口和删除证据确认了墓碑。 */
  MARKET_TOMBSTONE_CONFIRMED,

  /** 已墓碑化的市场重新出现并进入重生审查。 */
  MARKET_REBIRTH_CANDIDATE,

  /** 重生窗口以新一代完成。 */
  MARKET_REBIRTH_CONFIRMED,

  /** 市场标识被替换。 */
  MARKET_REPLACED,

  /** 完整扫描建立了新的环境基线，而未推进旧窗口。 */
  ENVIRONMENT_RESET,

  /** 该工具进入停牌。 */
  INSTRUMENT_SUSPENDED,

  /** 该工具进入退市审查。 */
  DELIST_REVIEW_STARTED,

  /** 该工具生命周期完成结算。 */
  INSTRUMENT_SETTLED,

  /** 该公司的策略哈希发生变化。 */
  POLICY_CHANGED,

  /** 已结算的市场重新出现，但被自动重生忽略。 */
  SETTLED_MARKET_IGNORED,

  /** 幂等键与另一个载荷冲突。 */
  IDEMPOTENCY_CONFLICT,

  /** 本地验证拒绝了该观察或命令。 */
  INVALID_OBSERVATION
}
