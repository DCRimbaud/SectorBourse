/*
 * 文件职责：承载参与者日初 Rust 规划返回的共享 DTO。
 * 边界：只持有已校验状态、开盘输入与 tick 身份，不执行衰减、夹紧、版本推进或哈希公式。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/** 一个市场日的参与者状态与开盘输入规划结果。 */
public final class ParticipantMarketDayPlanV1 {
  private final ParticipantFlowStateV1 state;
  private final ParticipantOpenInput openInput;
  private final String tickInputId;

  /** 创建不可变日初规划结果。 */
  public ParticipantMarketDayPlanV1(
      ParticipantFlowStateV1 state, ParticipantOpenInput openInput, String tickInputId) {
    this.state = Objects.requireNonNull(state, "state");
    this.openInput = Objects.requireNonNull(openInput, "openInput");
    this.tickInputId = Objects.requireNonNull(tickInputId, "tickInputId");
  }

  /** 返回下一日参与者流状态。 */
  public ParticipantFlowStateV1 state() {
    return state;
  }

  /** 返回当日开盘输入。 */
  public ParticipantOpenInput openInput() {
    return openInput;
  }

  /** 返回稳定 tick 输入身份。 */
  public String tickInputId() {
    return tickInputId;
  }
}
