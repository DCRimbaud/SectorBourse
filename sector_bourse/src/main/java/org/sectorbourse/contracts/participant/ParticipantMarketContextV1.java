/*
 * 文件职责：保存市场参与者模型的跨 tick/跨日可重放来源上下文。
 * 不变量：开盘、状态、策略、冲突状态和信号列表必须在标的、日期、代际和策略上闭合。
 * 边界：不保存市场预算、报价、账户、订单或第二份账本；当前流动性输入仍由快照所有。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/** 单个标的的生产参与者不可变来源上下文。 */
public final class ParticipantMarketContextV1 {
  private static final int MAX_SIGNALS = 128;
  private static final Comparator<PublicMarketSignalV1> SOURCE_ORDER =
      new Comparator<PublicMarketSignalV1>() {
        @Override
        public int compare(PublicMarketSignalV1 left, PublicMarketSignalV1 right) {
          return left.sourceHash().compareTo(right.sourceHash());
        }
      };

  private final ParticipantOpenInput openInput;
  private final ParticipantFlowStateV1 flowState;
  private final ParticipantFlowPolicyV1 flowPolicy;
  private final ConflictAdaptationStateV1 conflictState;
  private final List<PublicMarketSignalV1> sourceSignals;
  private final String contextHash;

  private ParticipantMarketContextV1(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals) {
    this.openInput = Objects.requireNonNull(openInput, "openInput");
    this.flowState = Objects.requireNonNull(flowState, "flowState");
    this.flowPolicy = Objects.requireNonNull(flowPolicy, "flowPolicy");
    this.conflictState = Objects.requireNonNull(conflictState, "conflictState");
    this.sourceSignals = immutableSignals(sourceSignals);
    validateRelations();
    this.contextHash = CanonicalParticipantHash.marketContext(this);
  }

  public static ParticipantMarketContextV1 create(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals) {
    return new ParticipantMarketContextV1(
        openInput, flowState, flowPolicy, conflictState, sourceSignals);
  }

  public ParticipantOpenInput openInput() {
    return openInput;
  }

  public ParticipantFlowStateV1 flowState() {
    return flowState;
  }

  public ParticipantFlowPolicyV1 flowPolicy() {
    return flowPolicy;
  }

  public ConflictAdaptationStateV1 conflictState() {
    return conflictState;
  }

  public List<PublicMarketSignalV1> sourceSignals() {
    return Collections.unmodifiableList(new ArrayList<PublicMarketSignalV1>(sourceSignals));
  }

  public String contextHash() {
    return contextHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantMarketContextV1)) {
      return false;
    }
    ParticipantMarketContextV1 that = (ParticipantMarketContextV1) other;
    return openInput.equals(that.openInput)
        && flowState.equals(that.flowState)
        && flowPolicy.equals(that.flowPolicy)
        && conflictState.equals(that.conflictState)
        && sourceSignals.equals(that.sourceSignals)
        && contextHash.equals(that.contextHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        openInput, flowState, flowPolicy, conflictState, sourceSignals, contextHash);
  }

  private void validateRelations() {
    if (!openInput.instrumentId().equals(flowState.instrumentId())
        || !openInput.instrumentId().equals(conflictState.instrumentId())
        || openInput.dayId() != flowState.dayId()
        || openInput.dayId() != conflictState.dayId()
        || !openInput.generationId().equals(flowState.sourceGeneration())
        || !openInput.participantStateHash().equals(flowState.stateHash())
        || openInput.participantPolicyVersion() != flowPolicy.participantPolicyVersion()
        || !flowState.participantModelVersion().equals(flowPolicy.modelVersion())
        || !flowState.lastPolicyHash().equals(flowPolicy.policyHash())) {
      throw new IllegalArgumentException("participant context identities or hashes disagree");
    }
  }

  private static List<PublicMarketSignalV1> immutableSignals(List<PublicMarketSignalV1> values) {
    Objects.requireNonNull(values, "sourceSignals");
    if (values.size() > MAX_SIGNALS) {
      throw new IllegalArgumentException("sourceSignals exceeds 128 entries");
    }
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(values.size());
    for (PublicMarketSignalV1 value : values) {
      copied.add(Objects.requireNonNull(value, "sourceSignal"));
    }
    Collections.sort(copied, SOURCE_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).sourceHash().equals(copied.get(index).sourceHash())) {
        throw new IllegalArgumentException("sourceSignals contain a duplicate source");
      }
    }
    return Collections.unmodifiableList(copied);
  }
}
