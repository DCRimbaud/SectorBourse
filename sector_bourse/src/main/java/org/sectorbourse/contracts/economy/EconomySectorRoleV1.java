// 枚举分类产出的中性经济角色，仅描述经济活动类型，不隐含任何安全或估值判断。
// UNCLASSIFIED 表示来源无法被安全分类，是唯一允许出现在未分类结果中的取值。

package org.sectorbourse.contracts.economy;

/** 由分类产生的中性经济角色，不隐含任何安全估值。 */
public enum EconomySectorRoleV1 {
  /** 初级生产，例如农业、开采或收获。 */
  PRODUCTIVE,

  /** 将原始投入转化为精炼产出。 */
  PROCESSING,

  /** 制造成品、设备或船舶。 */
  MANUFACTURING,

  /** 运输、仓储、港口和配送。 */
  LOGISTICS,

  /** 商业、行政、教育或其他服务活动。 */
  SERVICES,

  /** 军事、巡逻、情报和防御活动。 */
  DEFENSE,

  /** 政治或政府活动。 */
  GOVERNANCE,

  /** 人口支持、福利、文化和其他社会活动。 */
  SOCIAL,

  /** 长寿命建筑或行星工程。 */
  CAPITAL_PROJECT,

  /** 研究、科学和技术活动。 */
  RESEARCH,

  /** 银行、信贷和资本市场活动。 */
  FINANCE,

  /** 无法安全地对来源进行分类。 */
  UNCLASSIFIED
}
