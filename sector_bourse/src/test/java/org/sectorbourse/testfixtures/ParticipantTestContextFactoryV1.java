/*
 * 测试职责：构造满足协议字段形态的确定性参与者只读上下文夹具。
 * 边界：只存在于测试源码，不进入生产 JAR，不计算或复算规范哈希。
 */
package org.sectorbourse.testfixtures;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 参与者上下文测试夹具。 */
public final class ParticipantTestContextFactoryV1 {
  private static final String CONTEXT_PAYLOAD = "SXB-PMC-1:AA==";

  private ParticipantTestContextFactoryV1() {}

  /** 构造指定标的、游戏日和来源集合的只读上下文。 */
  public static ParticipantMarketContextV1 context(
      String instrumentId, long dayId, List<PublicMarketSignalV1> signals) {
    return context(instrumentId, dayId, Optional.<String>empty(), signals);
  }

  /** 构造带可选前日摘要哈希的只读上下文。 */
  public static ParticipantMarketContextV1 context(
      String instrumentId,
      long dayId,
      Optional<String> previousDaySummaryHash,
      List<PublicMarketSignalV1> signals) {
    List<PublicMarketSignalV1> copied =
        signals == null ? Collections.<PublicMarketSignalV1>emptyList() : new ArrayList<>(signals);
    ParticipantFlowPolicyV1 policy =
        TestParticipantMarketDayPlanPortV1.INSTANCE.currentDefaultPolicy();
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.fromRustProjection(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            dayId,
            1L,
            policy.modelVersion(),
            "0000000001",
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(500_000L),
            RatePpm.ofUnitInterval(100_000L),
            Quantity.ofUnits(100_000L),
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            policy.policyHash(),
            repeat('1'));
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
            previousDaySummaryHash,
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
        ConflictAdaptationStateV1.fromRustProjection(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            dayId,
            1L,
            policy.policyHash(),
            RatePpm.ofUnitInterval(0L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            RateBps.ofMinorUnits(0L),
            Collections.<String>emptyList(),
            repeat('2'));
    return ParticipantMarketContextV1.fromRustProjection(
        open, state, policy, conflict, copied, repeat('3'), CONTEXT_PAYLOAD);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
