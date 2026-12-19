// 参与者流投影契约：将一次 tick 聚合的观测、覆盖与 03 流动性输入绑定为不可变输出。
// 不变量：观测与覆盖的哈希、标的、日、tick 完全一致；流动性输入必须逐字段投影该观测，包括各流量、参与率、借券供给提示、压力、注意力与数据质量。
// 失败语义：任一闭合关系不满足在构造期抛出 IllegalArgumentException，禁止不一致投影外泄。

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
    validate();
  }

  /**
   * 创建一个已校验的参与者流投影。
   *
   * @param observation 精确 tick 观测
   * @param coverage 精确 tick 覆盖
   * @param liquidityInput 03 最终快照的契约输入
   * @return 不可变投影
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果哈希或身份不闭合
   */
  public static ParticipantFlowProjectionV1 create(
      ParticipantTickObservationV1 observation,
      ParticipantCoverageV1 coverage,
      ParticipantLiquidityInput liquidityInput) {
    return new ParticipantFlowProjectionV1(observation, coverage, liquidityInput);
  }

  /**
   * 返回精确 tick 观测。
   *
   * @return 参与者观测
   */
  public ParticipantTickObservationV1 observation() {
    return observation;
  }

  /**
   * 返回精确 tick 覆盖。
   *
   * @return 参与者覆盖
   */
  public ParticipantCoverageV1 coverage() {
    return coverage;
  }

  /**
   * 返回 03 流动性输入。
   *
   * @return 参与者流动性输入
   */
  public ParticipantLiquidityInput liquidityInput() {
    return liquidityInput;
  }

  private void validate() {
    if (!observation.coverageHash().equals(coverage.coverageHash())
        || !observation.instrumentId().equals(coverage.instrumentId())
        || observation.dayId() != coverage.dayId()
        || observation.tick() != coverage.tick()) {
      throw new IllegalArgumentException("observation and coverage must match");
    }
    if (!liquidityInput.instrumentId().equals(observation.instrumentId())
        || liquidityInput.dayId() != observation.dayId()
        || liquidityInput.tick() != observation.tick()
        || !liquidityInput.generationId().equals(observation.generationId())
        || !liquidityInput.retailFlowPpm().equals(observation.retailFlowPpm())
        || !liquidityInput.institutionFlowPpm().equals(observation.institutionFlowPpm())
        || !liquidityInput.factionFlowPpm().equals(observation.factionFlowPpm())
        || !liquidityInput.retailParticipationPpm().equals(observation.retailParticipationPpm())
        || !liquidityInput
            .institutionParticipationPpm()
            .equals(observation.institutionParticipationPpm())
        || !liquidityInput.factionParticipationPpm().equals(observation.factionParticipationPpm())
        || !liquidityInput.borrowSupplyHintUnits().equals(observation.borrowSupplyHintUnits())
        || !liquidityInput.flowPressureBps().equals(observation.flowPressureBps())
        || !liquidityInput.attentionPpm().equals(observation.attentionPpm())
        || !liquidityInput.liquidityStressPpm().equals(observation.liquidityStressPpm())
        || liquidityInput.dataQuality() != observation.dataQuality()) {
      throw new IllegalArgumentException("liquidity input must project the observation");
    }
  }
}
