/*
 * 职责：为同 observation 快照测试构造最小合法的已提交市场 lane、quote 与 view。
 * 边界：只使用确定性内存夹具，不读取游戏、原生会话或正式存档。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 交易读快照与修订键测试共用的已提交市场夹具。 */
public final class CommittedMarketTestFixtureV1 {
  public static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  private CommittedMarketTestFixtureV1() {}

  /** 创建绑定指定 generation 的确定性 runtime 身份。 */
  public static SessionRuntimeIdentityV1 identity(GenerationId generation) {
    Map<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      components.put(component, "test-" + component.name().toLowerCase(Locale.ROOT));
    }
    return new SessionRuntimeIdentityV1("runtime-observation-test", generation, components, HASH);
  }

  /** 创建指定 instrument/day/tick 的最小合法已提交市场状态。 */
  public static FillStagedCommitMarketStateV1 marketState(
      String instrumentId, GenerationId generation, long dayId, long tick, long cleanMarkRaw) {
    int ticksPerDay = 1;
    List<Quantity> cumulative = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> budgets = new ArrayList<Quantity>(ticksPerDay);
    List<Quantity> consumed = new ArrayList<Quantity>(ticksPerDay);
    for (int index = 0; index < ticksPerDay; index++) {
      budgets.add(Quantity.ofUnits(100L));
      cumulative.add(Quantity.ofUnits((long) (index + 1) * 100L));
      consumed.add(Quantity.ofUnits(0L));
    }
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            instrumentId,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            java.util.Optional.<String>empty(),
            java.util.Optional.<String>empty(),
            0L,
            0L,
            "market-test-v1",
            1L);
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            instrumentId,
            dayId,
            generation.value(),
            1L,
            repeat('c'),
            "open-input",
            repeat('f'),
            Quantity.ofUnits(100L),
            ticksPerDay,
            1L,
            repeat('d'),
            cumulative,
            budgets,
            repeat('e'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(0L),
            consumed,
            0L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            instrumentId,
            tick,
            dayId,
            generation.value(),
            Price.ofRaw(cleanMarkRaw),
            Price.ofRaw(Math.max(1L, cleanMarkRaw - 10L)),
            Price.ofRaw(Math.min(Price.MAX_RAW, cleanMarkRaw + 10L)),
            RateBps.ofMinorUnits(10L),
            RateBps.ofMinorUnits(10L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            impact.inventoryPressureBps(),
            RateBps.ofMinorUnits(100L),
            impact.stateVersion(),
            impact.impactStateHash(),
            1L,
            repeat('c'),
            repeat('b'),
            "open-input",
            repeat('f'),
            "liquidity-input",
            repeat('a'),
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        Price.ofRaw(cleanMarkRaw));
  }

  /** 创建只包含单个主 lane 的轻量已提交市场报价快照。 */
  public static CommittedMarketQuoteSnapshotV1 quotes(
      String instrumentId, GenerationId generation, long dayId, long tick, long cleanMarkRaw) {
    FillStagedCommitMarketStateV1 market =
        marketState(instrumentId, generation, dayId, tick, cleanMarkRaw);
    return new CommittedMarketQuoteSnapshotV1(
        identity(generation), market, Collections.singletonMap(instrumentId, market));
  }

  /** 创建由相同 quote 派生的轻量市场视图。 */
  public static CommittedMarketViewSnapshotV1 view(
      String instrumentId, GenerationId generation, long dayId, long tick, long cleanMarkRaw) {
    return new CommittedMarketViewSnapshotV1(
        quotes(instrumentId, generation, dayId, tick, cleanMarkRaw),
        Collections.<String, Price>emptyMap(),
        Collections.<String, List<Price>>emptyMap());
  }

  private static String repeat(char character) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(character);
    }
    return value.toString();
  }
}
