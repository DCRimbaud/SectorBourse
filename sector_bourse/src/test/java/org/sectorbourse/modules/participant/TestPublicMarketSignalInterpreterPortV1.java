/*
 * 职责：为主运行时测试提供独立、确定性的公开信号解释测试端口。
 * 边界：只存在于测试源码，不进入生产 JAR，不冒充 Rust 实现或玩家路径证据。
 */
package org.sectorbourse.modules.participant;

import java.util.Optional;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalInterpreterPortV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 测试用公开信号解释 oracle。 */
public final class TestPublicMarketSignalInterpreterPortV1
    implements PublicMarketSignalInterpreterPortV1 {
  /** 无状态测试单例。 */
  public static final TestPublicMarketSignalInterpreterPortV1 INSTANCE =
      new TestPublicMarketSignalInterpreterPortV1();

  private TestPublicMarketSignalInterpreterPortV1() {}

  @Override
  public Optional<ParticipantEventInputV1> interpret(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch) {
    long attention = 0L;
    long pressure = 0L;
    long faction = 0L;
    long liquidity = 0L;
    int active = 0;
    for (PublicMarketSignalV1 signal : batch.signals()) {
      if (!signal.activeOn(dayId)) {
        continue;
      }
      long weight = signal.sourceWeightPpm().ppm();
      attention = Math.addExact(attention, scale(signal.attentionDeltaPpm().ppm(), weight));
      pressure = Math.addExact(pressure, signal.effectivePressureDeltaBps().minorUnits());
      faction = Math.addExact(faction, scale(signal.factionActivationPpm().ppm(), weight));
      liquidity = Math.addExact(liquidity, scale(signal.liquidityReductionPpm().ppm(), weight));
      active++;
    }
    if (active == 0) {
      return Optional.empty();
    }
    String eventId = "test-" + batch.batchHash().substring(0, 16) + "-" + dayId + "-" + tick;
    return Optional.of(
        ParticipantEventInputV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            eventId,
            instrumentId,
            dayId,
            tick,
            RatePpm.ofPpm(clampSigned(attention)),
            RateBps.ofMinorUnits(clampSigned(pressure)),
            RatePpm.ofUnitInterval(Math.max(0L, Math.min(faction, 1_000_000L))),
            RatePpm.ofUnitInterval(Math.max(0L, Math.min(liquidity, 1_000_000L)))));
  }

  private static long scale(long value, long weight) {
    boolean negative = value < 0L;
    long magnitude = negative ? -value : value;
    long product = Math.multiplyExact(magnitude, weight);
    long scaled = (product + 500_000L) / 1_000_000L;
    return negative ? -scaled : scaled;
  }

  private static long clampSigned(long value) {
    return Math.max(-100_000_000L, Math.min(value, 100_000_000L));
  }
}
