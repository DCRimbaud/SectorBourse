// 默认 NPC 权益排除原因的稳定枚举，序数与名称构成跨版本契约，不得重排或删除。
// 每个常量对应一种可审计的排除诊断：未分类、规则冲突、角色不合规、非运营、玩家持有、非功能、在建、升级中、
// 角色不一致、目录缺项、目录重复代表、缺少商品锚、行业不受支持。顺序与 Rust 持久化名称一一对应。

package org.sectorbourse.contracts.equity;

/** 稳定原因：已分类的经济来源不能成为默认 NPC 权益。 */
public enum EconomyCompanyExclusionReasonV1 {
  /** 分类器未找到语义部门。 */
  UNCLASSIFIED,

  /** 多个不兼容的语义规则阻止了安全分类。 */
  CLASSIFICATION_CONFLICT,

  /** 该语义角色不属于默认运营公司策略。 */
  ROLE_NOT_ADMISSIBLE,

  /** 该来源是一个结构、未知 API 类型，或以其他方式非运营性质。 */
  NON_OPERATING_INDUSTRY_KIND,

  /** 所属市场属于玩家。 */
  PLAYER_OWNED,

  /** 该来源报告该行业为非功能性。 */
  NON_FUNCTIONAL,

  /** 该来源正在建设中。 */
  UNDER_CONSTRUCTION,

  /** 该来源正在升级。 */
  UPGRADING,

  /** 多个角色被分配给同一个聚合标识。 */
  INCONSISTENT_SECTOR_ROLE,

  /** 当前公司目录没有覆盖该势力与商品类别的正式条目。 */
  CATALOG_ENTRY_MISSING,

  /** 同一可移植目录公司已有收入更高的代表投影。 */
  DUPLICATE_CATALOG_COMPANY,

  /** 来源行业当前没有任何商品供给锚，不能投影成可运营公司。 */
  NO_COMMODITY_ANCHOR,

  /** 语义行业不在当前允许形成公司的九行业范围内。 */
  UNSUPPORTED_SECTOR
}
