/*
 * 职责：把一次 tick 的观测、覆盖与市场流动性输入组合为不可变 DTO。
 * 边界：只持有已由 Rust 校验的字段，不重复校验哈希、身份关系或流动性字段。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;

/** 一次确定性聚合参与者 tick 投影的不可变输出。 */
public final class ParticipantFlowProjectionV1 {
  private final ParticipantTickObservationV1 observation;
  private final ParticipantCoverageV1 coverage;
  private final ParticipantLiquidityInput liquidityInput;

  private ParticipantFlowProjectionV1(
      ParticipantTickObservationV1 observation,
      ParticipantCoverageV1 coverage,
      ParticipantLiquidityInput liquidityInput) {
    this.observation = Objects.requireNonNull(observation, "observation");
    this.coverage = Objects.requireNonNull(coverage, "coverage");
    this.liquidityInput = Objects.requireNonNull(liquidityInput, "liquidityInput");
  }

  /** 创建不可变投影 DTO。 */
  public static ParticipantFlowProjectionV1 create(
      ParticipantTickObservationV1 observation,
      ParticipantCoverageV1 coverage,
      ParticipantLiquidityInput liquidityInput) {
    return new ParticipantFlowProjectionV1(observation, coverage, liquidityInput);
  }

  public ParticipantTickObservationV1 observation() {
    return observation;
  }

  public ParticipantCoverageV1 coverage() {
    return coverage;
  }

  public ParticipantLiquidityInput liquidityInput() {
    return liquidityInput;
  }
}
