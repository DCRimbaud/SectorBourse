/*
 * 测试职责：构造满足参与者上下文身份、状态及哈希闭合关系的确定性只读上下文。
 * 边界：只存在于测试源码，不进入生产 JAR，不调用 ABI 或模拟生产 bootstrap 编排。
 */
package org.sectorbourse.testfixtures;

import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 参与者上下文测试夹具。 */
public final class ParticipantTestContextFactoryV1 {
  private ParticipantTestContextFactoryV1() {}

  /** 构造指定标的、游戏日和来源集合的闭合上下文。 */
  public static ParticipantMarketContextV1 context(
      String instrumentId, long dayId, List<PublicMarketSignalV1> signals) {
    List<PublicMarketSignalV1> copied = new ArrayList<PublicMarketSignalV1>(signals);
    ParticipantFlowPolicyV1 policy =
        TestParticipantMarketDayPlanPortV1.INSTANCE.currentDefaultPolicy();
    long pressure = 0L;
    for (PublicMarketSignalV1 signal : copied) {
      pressure = Math.addExact(pressure, signal.pressureDeltaBps().minorUnits());
    }
    long sentiment = Math.max(-100_000_000L, Math.min(pressure / 100L, 100_000_000L));
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            dayId,
            1L,
            policy.modelVersion(),
            "0000000001",
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofPpm(sentiment),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(500_000L),
            RatePpm.ofUnitInterval(100_000L),
            Quantity.ofUnits(100_000L),
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            policy.policyHash());
    ParticipantOpenInput open =
        ParticipantOpenInput.fromAuthoritativeFields(
            MarketSchemaVersions.SCHEMA_VERSION,
            "test-open",
            instrumentId,
            repeat('a'),
            dayId,
            "0000000001",
            42L,
            policy.policyHash(),
            policy.participantPolicyVersion(),
            1L,
            state.stateHash(),
            java.util.Optional.<String>empty(),
            repeat('b'),
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(400_000L),
            RatePpm.ofUnitInterval(100_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            Quantity.ofUnits(100_000L),
            DataQuality.VALID,
            repeat('f'));
    ConflictAdaptationStateV1 conflict =
        TestConflictAdaptationEngineV1.INSTANCE.initialize(
            ConflictAdaptationPolicyV1.currentDefault(), instrumentId, dayId, copied);
    ParticipantMarketContextV1 provisional =
        ParticipantMarketContextV1.fromRustProjection(
            open, state, policy, conflict, copied, repeat('0'), "SXB-PMC-1:AA==");
    String payload =
        org.sectorbourse.contracts.participant.ParticipantMarketContextCodecV1.encode(provisional);
    return ParticipantMarketContextV1.fromRustProjection(
        open,
        state,
        policy,
        conflict,
        copied,
        org.sectorbourse.contracts.participant.ParticipantMarketContextHashVerifier.recompute(
            provisional),
        payload);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
