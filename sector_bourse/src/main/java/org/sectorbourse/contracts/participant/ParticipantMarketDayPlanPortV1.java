/*
 * 文件职责：声明参与者市场日初规划的窄端口。
 * 边界：只传递生成号、工具、日期、股本、前日上下文和已解释事件；全部状态公式由实现方承担。
 */
package org.sectorbourse.contracts.participant;

import java.util.List;
import java.util.Optional;

/** 参与者市场日初状态与稳定身份规划端口。 */
public interface ParticipantMarketDayPlanPortV1 {
  /** 返回始终拒绝的未绑定端口。 */
  static ParticipantMarketDayPlanPortV1 unbound() {
    return new ParticipantMarketDayPlanPortV1() {
      @Override
      public ParticipantMarketDayPlanV1 plan(
          String generationId,
          String instrumentId,
          long dayId,
          long seed,
          long sharesOutstandingUnits,
          String instrumentSpecHash,
          long participantPolicyVersion,
          String participantModelVersion,
          String policyHash,
          String marketOpenBaseHash,
          Optional<String> previousDaySummaryHash,
          Optional<ParticipantMarketContextV1> previousContext,
          Optional<ParticipantEventInputV1> eventInput) {
        throw new IllegalStateException("participant market day plan port is unbound");
      }

      @Override
      public List<Integer> selectCurrentSignals(
          long dayId,
          List<PublicMarketSignalV1> previousSignals,
          List<PublicMarketSignalV1> sourceSignals) {
        throw new IllegalStateException("participant market day plan port is unbound");
      }

      @Override
      public ParticipantFlowPolicyV1 currentDefaultPolicy() {
        throw new IllegalStateException("participant market day plan port is unbound");
      }
    };
  }

  /** 规划一个市场日的参与者状态、开盘输入与稳定 tick 身份。 */
  ParticipantMarketDayPlanV1 plan(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      String instrumentSpecHash,
      long participantPolicyVersion,
      String participantModelVersion,
      String policyHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      Optional<ParticipantMarketContextV1> previousContext,
      Optional<ParticipantEventInputV1> eventInput);

  /** 返回目标日首次出现或载荷变化的源信号索引，并保持源列表顺序。 */
  List<Integer> selectCurrentSignals(
      long dayId,
      List<PublicMarketSignalV1> previousSignals,
      List<PublicMarketSignalV1> sourceSignals);

  /** 返回当前版本化默认参与者资金流策略。 */
  ParticipantFlowPolicyV1 currentDefaultPolicy();
}
