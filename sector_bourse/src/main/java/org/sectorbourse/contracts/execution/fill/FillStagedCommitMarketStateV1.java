// 不可变组合：参与分阶段成交的流动性快照、日状态、影响状态、工具状态、可用性与可执行价格。
// 构造时校验跨对象标识一致：instrumentId、dayId、generationId、impactStateHash 与 stateVersion 必须匹配，否则抛
// IllegalArgumentException。
// executablePrice 默认取快照 cleanMark，必须与分阶段报价前像匹配；equals/hashCode 基于全部六个字段。
// 任何参数为 null 时抛 NullPointerException。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;

/** 参与分阶段成交的三个市场状态的不可变组合。 */
public final class FillStagedCommitMarketStateV1 {
  /** 最终流动性快照。 */
  private final LiquiditySnapshot snapshot;

  /** 每日流动性状态。 */
  private final LiquidityDayState dayState;

  /** 规范影响状态。 */
  private final ImpactState impactState;

  /** 此执行状态下已提交的长期有效的工具状态。 */
  private final InstrumentStatus instrumentStatus;

  /** 此执行状态下已提交的当前执行可用性。 */
  private final InstrumentAvailability availability;

  /** 已提交的可执行价格，必须与分阶段报价前像匹配。 */
  private final Price executablePrice;

  /** 可选的参与者来源上下文；旧市场链可以为空。 */
  private final Optional<ParticipantMarketContextV1> participantContext;

  /**
   * 创建一个不可变的市场状态组合。
   *
   * @param snapshot 最终流动性快照
   * @param dayState 每日流动性状态
   * @param impactState 规范影响状态
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果明显的跨对象标识不一致
   */
  public FillStagedCommitMarketStateV1(
      LiquiditySnapshot snapshot, LiquidityDayState dayState, ImpactState impactState) {
    this(
        snapshot,
        dayState,
        impactState,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        snapshot.cleanMark());
  }

  /**
   * 创建一个带执行可用性证据的不可变市场状态组合。
   *
   * @param snapshot 最终流动性快照
   * @param dayState 每日流动性状态
   * @param impactState 规范影响状态
   * @param instrumentStatus 已提交的工具状态
   * @param availability 已提交的执行可用性
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果明显的跨对象标识不一致
   */
  public FillStagedCommitMarketStateV1(
      LiquiditySnapshot snapshot,
      LiquidityDayState dayState,
      ImpactState impactState,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability) {
    this(snapshot, dayState, impactState, instrumentStatus, availability, snapshot.cleanMark());
  }

  /**
   * 创建一个带完整执行报价前像的不可变市场状态组合。
   *
   * @param snapshot 最终流动性快照
   * @param dayState 每日流动性状态
   * @param impactState 规范影响状态
   * @param instrumentStatus 已提交的工具状态
   * @param availability 已提交的执行可用性
   * @param executablePrice 已提交的可执行价格
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果明显的跨对象标识不一致
   */
  public FillStagedCommitMarketStateV1(
      LiquiditySnapshot snapshot,
      LiquidityDayState dayState,
      ImpactState impactState,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Price executablePrice) {
    this(
        snapshot,
        dayState,
        impactState,
        instrumentStatus,
        availability,
        executablePrice,
        Optional.<ParticipantMarketContextV1>empty());
  }

  /** 创建一个带参与者来源上下文的不可变市场状态组合。 */
  public FillStagedCommitMarketStateV1(
      LiquiditySnapshot snapshot,
      LiquidityDayState dayState,
      ImpactState impactState,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Price executablePrice,
      Optional<ParticipantMarketContextV1> participantContext) {
    this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
    this.dayState = Objects.requireNonNull(dayState, "dayState");
    this.impactState = Objects.requireNonNull(impactState, "impactState");
    this.instrumentStatus = Objects.requireNonNull(instrumentStatus, "instrumentStatus");
    this.availability = Objects.requireNonNull(availability, "availability");
    this.executablePrice = Objects.requireNonNull(executablePrice, "executablePrice");
    this.participantContext = Objects.requireNonNull(participantContext, "participantContext");
    if (!snapshot.instrumentId().equals(dayState.instrumentId())
        || !snapshot.instrumentId().equals(impactState.instrumentId())
        || snapshot.dayId() != dayState.dayId()
        || !snapshot.generationId().equals(dayState.generationId())
        || !snapshot.impactStateHash().equals(impactState.impactStateHash())
        || snapshot.impactStateVersion() != impactState.stateVersion()) {
      throw new IllegalArgumentException("market-state composite identities disagree");
    }
    if (this.participantContext.isPresent()) {
      ParticipantMarketContextV1 context = this.participantContext.get();
      if (!context.openInput().inputId().equals(snapshot.participantOpenInputId())
          || !context.openInput().inputHash().equals(snapshot.participantOpenInputHash())
          || !context.openInput().instrumentId().equals(snapshot.instrumentId())
          || !context.openInput().generationId().equals(snapshot.generationId())
          || context.openInput().dayId() != snapshot.dayId()) {
        throw new IllegalArgumentException(
            "participant context does not match the liquidity snapshot");
      }
    }
  }

  /**
   * 返回最终流动性快照。
   *
   * @return 不可变快照
   */
  public LiquiditySnapshot snapshot() {
    return snapshot;
  }

  /**
   * 返回每日流动性状态。
   *
   * @return 不可变的日状态
   */
  public LiquidityDayState dayState() {
    return dayState;
  }

  /**
   * 返回规范影响状态。
   *
   * @return 不可变影响状态
   */
  public ImpactState impactState() {
    return impactState;
  }

  /**
   * 返回已提交的工具状态。
   *
   * @return 工具状态
   */
  public InstrumentStatus instrumentStatus() {
    return instrumentStatus;
  }

  /**
   * 返回已提交的执行可用性。
   *
   * @return 执行可用性
   */
  public InstrumentAvailability availability() {
    return availability;
  }

  /**
   * 返回与快照前像一起捕获的已提交可执行价格。
   *
   * @return 已提交买/卖范围内的可执行价格
   */
  public Price executablePrice() {
    return executablePrice;
  }

  /** 返回可选的参与者来源上下文。 */
  public Optional<ParticipantMarketContextV1> participantContext() {
    return participantContext;
  }

  /**
   * 比较全部三个状态。
   *
   * @param other 候选对象
   * @return 当所有状态相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedCommitMarketStateV1)) {
      return false;
    }
    FillStagedCommitMarketStateV1 that = (FillStagedCommitMarketStateV1) other;
    return snapshot.equals(that.snapshot)
        && dayState.equals(that.dayState)
        && impactState.equals(that.impactState)
        && instrumentStatus == that.instrumentStatus
        && availability == that.availability
        && executablePrice.equals(that.executablePrice)
        && participantContext.equals(that.participantContext);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        snapshot,
        dayState,
        impactState,
        instrumentStatus,
        availability,
        executablePrice,
        participantContext);
  }
}
