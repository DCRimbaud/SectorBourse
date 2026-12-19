/*
 * 职责：仅在一次离线重放运行期间使用可变的包私有工作状态。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
package org.sectorbourse.modules.market.replay;

import java.util.Optional;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDefinitionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;

/** 仅在一次离线重放运行期间使用可变的包私有工作状态。 */
final class ReplayInstrumentState {
  final NoPlayerMarketInstrumentDefinitionV1 definition;
  final int instrumentIndex;
  ParticipantFlowStateV1 participantState;
  ImpactState impactState;
  Price cleanMark;
  String previousBaseHash;
  String previousSnapshotHash;
  Optional<String> previousDaySummaryHash;
  long stateVersion;

  ReplayInstrumentState(
      NoPlayerMarketInstrumentDefinitionV1 definition,
      int instrumentIndex,
      ParticipantFlowStateV1 participantState,
      ImpactState impactState,
      Price cleanMark,
      String previousBaseHash,
      String previousSnapshotHash,
      Optional<String> previousDaySummaryHash,
      long stateVersion) {
    this.definition = definition;
    this.instrumentIndex = instrumentIndex;
    this.participantState = participantState;
    this.impactState = impactState;
    this.cleanMark = cleanMark;
    this.previousBaseHash = previousBaseHash;
    this.previousSnapshotHash = previousSnapshotHash;
    this.previousDaySummaryHash = previousDaySummaryHash;
    this.stateVersion = stateVersion;
  }
}
