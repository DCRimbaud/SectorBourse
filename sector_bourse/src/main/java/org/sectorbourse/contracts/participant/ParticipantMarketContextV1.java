/*
 * 职责：承载 Rust 投影出的参与者市场上下文不可变 DTO。
 * 边界：只保存字段、规范哈希与 Rust 持有的完整规范载荷，不解析载荷，也不计算或核验哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/** 单个标的的生产参与者不可变来源上下文。 */
public final class ParticipantMarketContextV1 {
  private final ParticipantOpenInput openInput;
  private final ParticipantFlowStateV1 flowState;
  private final ParticipantFlowPolicyV1 flowPolicy;
  private final ConflictAdaptationStateV1 conflictState;
  private final List<PublicMarketSignalV1> sourceSignals;
  private final String contextHash;
  private final String canonicalPayload;

  private ParticipantMarketContextV1(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals,
      String contextHash,
      String canonicalPayload) {
    this.openInput = Objects.requireNonNull(openInput, "openInput");
    this.flowState = Objects.requireNonNull(flowState, "flowState");
    this.flowPolicy = Objects.requireNonNull(flowPolicy, "flowPolicy");
    this.conflictState = Objects.requireNonNull(conflictState, "conflictState");
    Objects.requireNonNull(sourceSignals, "sourceSignals");
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(sourceSignals.size());
    for (PublicMarketSignalV1 signal : sourceSignals) {
      copied.add(Objects.requireNonNull(signal, "sourceSignal"));
    }
    this.sourceSignals = Collections.unmodifiableList(copied);
    this.contextHash = Objects.requireNonNull(contextHash, "contextHash");
    this.canonicalPayload = Objects.requireNonNull(canonicalPayload, "canonicalPayload");
  }

  /** 从 Rust 已校验上下文投影重建不可变值。 */
  public static ParticipantMarketContextV1 fromRustProjection(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals,
      String contextHash,
      String canonicalPayload) {
    return new ParticipantMarketContextV1(
        openInput,
        flowState,
        flowPolicy,
        conflictState,
        sourceSignals,
        contextHash,
        canonicalPayload);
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

  /** 返回 Rust 持有的完整规范 `SXB-PMC-1:` 载荷。 */
  public String canonicalPayload() {
    return canonicalPayload;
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
        && contextHash.equals(that.contextHash)
        && canonicalPayload.equals(that.canonicalPayload);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        openInput,
        flowState,
        flowPolicy,
        conflictState,
        sourceSignals,
        contextHash,
        canonicalPayload);
  }
}
