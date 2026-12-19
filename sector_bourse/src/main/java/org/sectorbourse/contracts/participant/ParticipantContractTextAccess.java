/*
 * 文件职责：为其他模块提供参与者 schema 的只读字段校验入口。
 * 边界：仅转发稳定文本、非负和单位区间规则，不暴露可构造状态或游戏适配逻辑。
 */
package org.sectorbourse.contracts.participant;

import org.sectorbourse.contracts.market.RatePpm;

/** 参与者契约校验的公共窄入口。 */
public final class ParticipantContractTextAccess {
  private ParticipantContractTextAccess() {}

  public static String requireInstrumentId(String value, String label) {
    return ParticipantContractText.requireInstrumentId(value, label);
  }

  public static void requireNonNegative(long value, String label) {
    ParticipantContractText.requireNonNegative(value, label);
  }

  public static RatePpm requireUnitInterval(RatePpm value, String label) {
    return ParticipantContractText.requireUnitInterval(value, label);
  }
}
