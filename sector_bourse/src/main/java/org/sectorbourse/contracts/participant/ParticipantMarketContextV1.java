/*
 * 文件职责：保存 Rust 原生边界返回的参与者市场上下文只读镜像及规范载荷。
 * 不变量：镜像只由 Rust 投影构造，字段关系、排序、哈希和载荷 canonicality 由 Rust 持有。
 * 边界：不保存市场预算、报价、账户、订单或第二份账本；不计算上下文哈希或业务关系。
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
    this.sourceSignals = copySignals(sourceSignals);
    this.contextHash = ParticipantContractText.requireHashRef(contextHash, "contextHash");
    if (canonicalPayload == null || !canonicalPayload.startsWith("SXB-PMC-1:")) {
      throw new IllegalArgumentException("participant context canonical payload is invalid");
    }
    this.canonicalPayload = canonicalPayload;
  }

  /**
   * 从 Rust 返回的规范投影建立只读镜像。
   *
   * <p>关系、排序、哈希和载荷 canonicality 由 Rust 原生边界负责；这里只校验协议字段形态。
   */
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

  /**
   * 从生成式 typed 字段重建只读镜像，并核对 Rust 返回的上下文哈希。
   *
   * <p>子字段已由各自构造器复算哈希；这里再复算上下文哈希，拒绝任何字段或哈希漂移。
   */
  public static ParticipantMarketContextV1 fromRustTypedProjection(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals,
      String expectedContextHash,
      String canonicalPayload) {
    String expected = ParticipantContractText.requireHashRef(expectedContextHash, "contextHash");
    String computed =
        CanonicalParticipantHash.context(
            openInput, flowState, flowPolicy, conflictState, sourceSignals);
    if (!computed.equals(expected)) {
      throw new IllegalArgumentException("participant context hash is inconsistent");
    }
    return fromRustProjection(
        openInput, flowState, flowPolicy, conflictState, sourceSignals, computed, canonicalPayload);
  }

  /** 从已校验的版本化二进制载荷重建只读镜像并计算上下文哈希。 */
  public static ParticipantMarketContextV1 fromRustBinaryProjection(
      ParticipantOpenInput openInput,
      ParticipantFlowStateV1 flowState,
      ParticipantFlowPolicyV1 flowPolicy,
      ConflictAdaptationStateV1 conflictState,
      List<PublicMarketSignalV1> sourceSignals,
      String canonicalPayload) {
    return fromRustProjection(
        openInput,
        flowState,
        flowPolicy,
        conflictState,
        sourceSignals,
        CanonicalParticipantHash.context(
            openInput, flowState, flowPolicy, conflictState, sourceSignals),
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

  private static List<PublicMarketSignalV1> copySignals(List<PublicMarketSignalV1> values) {
    Objects.requireNonNull(values, "sourceSignals");
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(values.size());
    for (PublicMarketSignalV1 value : values) {
      copied.add(Objects.requireNonNull(value, "sourceSignal"));
    }
    return Collections.unmodifiableList(copied);
  }
}
