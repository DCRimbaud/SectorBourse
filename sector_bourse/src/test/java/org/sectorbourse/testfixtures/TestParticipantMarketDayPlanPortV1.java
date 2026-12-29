/*
 * 测试职责：提供 Rust 冻结默认资金流策略对应的只读测试 DTO。
 * 边界：只存在于测试源码，不进入生产 JAR，也不计算策略哈希。
 */
package org.sectorbourse.testfixtures;

import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;

/** 测试专用默认参与者资金流策略。 */
public final class TestParticipantMarketDayPlanPortV1 {
  /** 无状态测试单例。 */
  public static final TestParticipantMarketDayPlanPortV1 INSTANCE =
      new TestParticipantMarketDayPlanPortV1();

  private static final String DEFAULT_POLICY_HASH =
      "99cb6e1d1af26a5cebfdaf7c85380d8f3189a24b2f62fcfb8f1c1be018205903";

  private TestParticipantMarketDayPlanPortV1() {}

  /** 返回冻结的默认参与者资金流策略 DTO。 */
  public ParticipantFlowPolicyV1 currentDefaultPolicy() {
    return ParticipantFlowPolicyV1.fromRustProjection(
        1,
        1,
        3L,
        "participant-flow-v3",
        RatePpm.ofPpm(500_000L),
        RatePpm.ofUnitInterval(800_000L),
        RatePpm.ofUnitInterval(700_000L),
        RateBps.ofMinorUnits(5_000L),
        RateBps.ofMinorUnits(4_000L),
        RateBps.ofMinorUnits(3_000L),
        RateBps.ofMinorUnits(500_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(150_000L),
        RatePpm.ofUnitInterval(900_000L),
        RatePpm.ofUnitInterval(100_000L),
        Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(100_000L),
        DEFAULT_POLICY_HASH);
  }
}
