/*
 * 测试职责：验证公开信号在多市场、重复事件、持续信号和重名 Mod 商品下的确定性行为。
 * 边界：使用内存经济与公司夹具，不加载游戏、不启动 DLL、不读取正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

/** 公开市场信号适配器测试。 */
class StarsectorPublicMarketSignalAdapterTest {
  private static final String FACTION = "hegemony";
  private static final long DAY = 10L;

  private final StarsectorPublicMarketSignalAdapter adapter =
      new StarsectorPublicMarketSignalAdapter();

  @Test
  void oneEventAcrossTwoMarketsProducesDistinctPerMarketSignals() {
    Fixture fixture =
        fixture(
            Arrays.asList(
                market("market-a", commodity("ore", "vanilla", 2, 0)),
                market("market-b", commodity("ore", "vanilla", 2, 0))));
    List<GamePublicEventObservation> events =
        Arrays.asList(event("event-a", "market-a", "ore"), event("event-a", "market-b", "ore"));

    Map<String, PublicMarketSignalBatchV1> batches =
        adapter.adapt(fixture.snapshot, fixture.projections, DAY, events);
    List<PublicMarketSignalV1> signals = onlyBatch(batches).signals();

    assertEquals(2, signals.size());
    assertEquals(new TreeSet<String>(Arrays.asList("market-a", "market-b")), marketIds(signals));
    assertNotEquals(signals.get(0).sourceId(), signals.get(1).sourceId());
    for (PublicMarketSignalV1 signal : signals) {
      assertEquals(PublicMarketSignalKindV1.INDUSTRY_DISRUPTION, signal.kind());
    }
  }

  @Test
  void duplicateEventAndDisruptedIndustryAreCountedOncePerMarket() {
    Fixture damaged =
        fixture(
            Collections.singletonList(market("market-a", commodity("ore", "vanilla", 2, 0))), true);

    Map<String, PublicMarketSignalBatchV1> batches =
        adapter.adapt(
            damaged.snapshot,
            damaged.projections,
            DAY,
            Collections.singletonList(event("event-a", "market-a", "ore")));
    List<PublicMarketSignalV1> signals = onlyBatch(batches).signals();
    List<PublicMarketSignalV1> industryOnly =
        onlyBatch(
                adapter.adapt(
                    damaged.snapshot,
                    damaged.projections,
                    DAY,
                    Collections.<GamePublicEventObservation>emptyList()))
            .signals();

    assertEquals(1, signals.size());
    assertEquals(PublicMarketSignalKindV1.INDUSTRY_DISRUPTION, signals.get(0).kind());
    assertEquals(1, industryOnly.size());
    assertEquals(industryOnly.get(0).sourceId(), signals.get(0).sourceId());
  }

  @Test
  void directionalMarketConditionDoesNotRequireCampaignEventKeyword() {
    Fixture fixture =
        fixture(
            Collections.singletonList(
                marketWithConditions(
                    "market-a",
                    Collections.singletonList(
                        condition("recent_unrest", "unrest-a", Collections.<String>emptyList())),
                    commodity("ore", "vanilla", 0, 0))));

    PublicMarketSignalV1 signal =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot,
                    fixture.projections,
                    DAY,
                    Collections.<GamePublicEventObservation>emptyList()))
            .signals()
            .get(0);

    assertEquals(PublicMarketSignalKindV1.MARKET_STRESS, signal.kind());
    assertTrue(signal.sourceId().startsWith("sxb.condition."));
    assertTrue(signal.effectivePressureDeltaBps().minorUnits() < 0L);
    assertTrue(signal.liquidityReductionPpm().ppm() > 0L);
  }

  @Test
  void unknownModConditionProducesAttentionWithoutInventedDirection() {
    Fixture fixture =
        fixture(
            Collections.singletonList(
                marketWithConditions(
                    "market-a",
                    Collections.singletonList(
                        condition(
                            "mod_recent_unrest_variant",
                            "unknown-a",
                            Collections.singletonList("ore"))),
                    commodity("ore", "vanilla", 0, 0))));

    PublicMarketSignalV1 signal =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot,
                    fixture.projections,
                    DAY,
                    Collections.<GamePublicEventObservation>emptyList()))
            .signals()
            .get(0);

    assertEquals(PublicMarketSignalKindV1.CAMPAIGN_EVENT, signal.kind());
    assertEquals(0L, signal.effectivePressureDeltaBps().minorUnits());
    assertTrue(signal.attentionDeltaPpm().ppm() > 0L);
    assertEquals(0L, signal.liquidityReductionPpm().ppm());
  }

  @Test
  void eventNameWithoutCommodityOrPriceEvidenceCannotInventDirection() {
    Fixture fixture =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "vanilla", 0, 0))));

    PublicMarketSignalV1 signal =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot,
                    fixture.projections,
                    DAY,
                    Collections.singletonList(
                        eventWithoutCommodity(
                            "catastrophic_failure", "event-no-target", "market-a"))))
            .signals()
            .get(0);

    assertEquals(PublicMarketSignalKindV1.CAMPAIGN_EVENT, signal.kind());
    assertEquals(0L, signal.effectivePressureDeltaBps().minorUnits());
  }

  @Test
  void actualExpensivePriceUpdateMakesCommoditySupplierPositive() {
    Fixture fixture =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "vanilla", 0, 0))));
    GamePublicEventObservation event =
        eventWithPrice(
            "catastrophic_failure",
            "event-price",
            "market-a",
            "ore",
            GamePriceUpdateObservation.StateV1.EXPENSIVE);

    PublicMarketSignalV1 signal =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot, fixture.projections, DAY, Collections.singletonList(event)))
            .signals()
            .get(0);

    assertEquals(PublicMarketSignalKindV1.COMMODITY_DEFICIT, signal.kind());
    assertTrue(signal.effectivePressureDeltaBps().minorUnits() > 0L);
  }

  @Test
  void normalActualPriceStateSuppressesNegativeEventKeyword() {
    Fixture fixture =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "vanilla", 0, 0))));
    GamePublicEventObservation event =
        eventWithPrice(
            "catastrophic_failure",
            "event-normal-price",
            "market-a",
            "ore",
            GamePriceUpdateObservation.StateV1.NORMAL);

    PublicMarketSignalV1 signal =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot, fixture.projections, DAY, Collections.singletonList(event)))
            .signals()
            .get(0);

    assertEquals(PublicMarketSignalKindV1.CAMPAIGN_EVENT, signal.kind());
    assertEquals(0L, signal.effectivePressureDeltaBps().minorUnits());
  }

  @Test
  void sameRawCommodityIdFromDifferentModsKeepsBothNamespaces() {
    Fixture fixture =
        fixture(
            Collections.singletonList(
                market(
                    "market-a", commodity("ore", "mod-a", 2, 0), commodity("ore", "mod-b", 3, 0))));

    List<PublicMarketSignalV1> signals =
        onlyBatch(
                adapter.adapt(fixture.snapshot, fixture.projections, DAY, Collections.emptyList()))
            .signals();

    assertEquals(2, signals.size());
    assertEquals(
        new TreeSet<String>(Arrays.asList("mod-a:ore", "mod-b:ore")), commodityIds(signals));
    assertNotEquals(signals.get(0).sourceId(), signals.get(1).sourceId());
  }

  @Test
  void sourceIdentityIsStableWhenObservedQuantityChanges() {
    Fixture first =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "mod-a", 1, 0))));
    Fixture second =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "mod-a", 7, 0))));

    PublicMarketSignalV1 firstSignal =
        onlyBatch(adapter.adapt(first.snapshot, first.projections, DAY, Collections.emptyList()))
            .signals()
            .get(0);
    PublicMarketSignalV1 secondSignal =
        onlyBatch(adapter.adapt(second.snapshot, second.projections, DAY, Collections.emptyList()))
            .signals()
            .get(0);

    assertEquals(firstSignal.sourceId(), secondSignal.sourceId());
  }

  @Test
  void ambiguousEventCommodityNamespaceFailsClosed() {
    Fixture fixture =
        fixture(
            Collections.singletonList(
                market(
                    "market-a", commodity("ore", "mod-a", 0, 0), commodity("ore", "mod-b", 0, 0))));

    Map<String, PublicMarketSignalBatchV1> batches =
        adapter.adapt(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(event("event-a", "market-a", "ore")));

    assertTrue(batches.isEmpty());
  }

  @Test
  void namespacedEventCommodityMatchesTheIndustryRawCommodityId() {
    Fixture fixture =
        fixture(Collections.singletonList(market("market-a", commodity("ore", "mod-a", 0, 0))));

    List<PublicMarketSignalV1> signals =
        onlyBatch(
                adapter.adapt(
                    fixture.snapshot,
                    fixture.projections,
                    DAY,
                    Collections.singletonList(event("event-a", "market-a", "mod-a:ore"))))
            .signals();

    assertEquals(1, signals.size());
    assertEquals("mod-a:ore", signals.get(0).relatedCommodityId().orElse(""));
    assertTrue(signals.get(0).sourceId().matches("[a-z][a-z0-9._:-]{0,95}"));
  }

  @Test
  void expiringSignalRemainsActiveForItsWholeDeclaredWindow() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.FACTION_HOSTILITY,
            "event-window",
            DAY,
            "market-a",
            FACTION,
            Optional.<String>empty(),
            RatePpm.ofPpm(100_000L),
            RateBps.ofMinorUnits(-100_000L),
            RatePpm.ofUnitInterval(200_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(800_000L),
            5);

    assertTrue(signal.activeOn(DAY));
    assertTrue(signal.activeOn(DAY + 5L));
    assertFalse(signal.activeOn(DAY + 6L));
  }

  private static Fixture fixture(List<MarketFixture> markets) {
    return fixture(markets, false);
  }

  private static Fixture fixture(List<MarketFixture> markets, boolean disrupted) {
    List<EconomySectorClassificationV1> classifications =
        new ArrayList<EconomySectorClassificationV1>();
    List<GameMarketObservation> observations = new ArrayList<GameMarketObservation>();
    for (MarketFixture market : markets) {
      classifications.add(classification(market.marketId));
      observations.add(observation(market, disrupted));
    }
    EconomySectorClassificationBatchV1 classificationBatch =
        new EconomySectorClassificationBatchV1(classifications);
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService().project(classificationBatch, DAY);
    GameEconomySnapshot snapshot =
        new GameEconomySnapshot(
            identity(),
            1,
            observations.size(),
            0,
            0,
            0,
            0,
            0,
            Collections.singletonList("vanilla"),
            observations.size(),
            1,
            observations.size(),
            Collections.singletonList("heavy-industry"),
            observations,
            classificationBatch);
    return new Fixture(snapshot, projections);
  }

  private static EconomySectorClassificationV1 classification(String marketId) {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            marketId,
            FACTION,
            "heavy-industry",
            Optional.of("Heavy Industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            OptionalLong.of(0L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.classified(
        observation,
        new EconomySectorDefinitionV1("manufacturing", EconomySectorRoleV1.MANUFACTURING),
        "rule-manufacturing",
        Collections.singletonList("rule-manufacturing"),
        EconomyAggregationKeyV1.forFactionSector(FACTION, "manufacturing"));
  }

  private static GameMarketObservation observation(MarketFixture market, boolean disrupted) {
    GameIndustryObservation industry =
        new GameIndustryObservation(
            "heavy-industry",
            "Heavy Industry",
            "vanilla",
            Collections.<String>emptyList(),
            true,
            false,
            false,
            !disrupted,
            disrupted,
            false,
            false,
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            disrupted ? OptionalLong.of(1_000L) : OptionalLong.of(0L),
            Collections.singletonList("ore"),
            Collections.<String>emptyList());
    List<GameCommodityObservation> commodities = new ArrayList<GameCommodityObservation>();
    for (CommodityFixture commodity : market.commodities) {
      commodities.add(
          new GameCommodityObservation(
              commodity.id,
              commodity.id,
              commodity.sourceModId,
              Collections.<String>emptyList(),
              commodity.deficit,
              10,
              0,
              0L,
              100_000L,
              120_000L,
              80_000L,
              0,
              0,
              commodity.deficit,
              commodity.excess,
              false,
              true,
              false));
    }
    return new GameMarketObservation(
        market.marketId,
        market.marketId,
        FACTION,
        FACTION,
        5,
        false,
        OptionalLong.of(8_000L),
        OptionalLong.of(1_000L),
        OptionalLong.of(10_000L),
        OptionalLong.of(2_000L),
        OptionalLong.of(1_500L),
        OptionalLong.of(500L),
        Collections.<String>emptyList(),
        Collections.singletonList("Heavy Industry"),
        Collections.singletonList("heavy-industry"),
        commodities.size(),
        Collections.singletonList(industry),
        commodities,
        market.conditions);
  }

  private static GameRuntimeIdentity identity() {
    return new GameRuntimeIdentity(
        "0.98a-RC8", "Cycle 1", "player", "player", "seed", "normal", false);
  }

  private static MarketFixture market(String marketId, CommodityFixture... commodities) {
    return new MarketFixture(
        marketId,
        Arrays.asList(commodities),
        Collections.<GameMarketConditionObservation>emptyList());
  }

  private static MarketFixture marketWithConditions(
      String marketId,
      List<GameMarketConditionObservation> conditions,
      CommodityFixture... commodities) {
    return new MarketFixture(marketId, Arrays.asList(commodities), conditions);
  }

  private static CommodityFixture commodity(
      String id, String sourceModId, int deficit, int excess) {
    return new CommodityFixture(id, sourceModId, deficit, excess);
  }

  private static GamePublicEventObservation event(
      String eventId, String marketId, String commodityId) {
    return new GamePublicEventObservation(
        "industry_disruption",
        eventId,
        "",
        marketId,
        FACTION,
        Collections.singletonList(commodityId));
  }

  private static GamePublicEventObservation eventWithoutCommodity(
      String eventType, String eventId, String marketId) {
    return new GamePublicEventObservation(
        eventType, eventId, "", marketId, FACTION, Collections.<String>emptyList());
  }

  private static GamePublicEventObservation eventWithPrice(
      String eventType,
      String eventId,
      String marketId,
      String commodityId,
      GamePriceUpdateObservation.StateV1 state) {
    GamePriceUpdateObservation update =
        new GamePriceUpdateObservation(
            marketId,
            commodityId,
            state,
            OptionalLong.of(100_000L),
            OptionalLong.of(120_000L),
            OptionalLong.of(1_000L),
            OptionalLong.of(500L),
            DAY);
    return new GamePublicEventObservation(
        eventType,
        eventId,
        "",
        marketId,
        FACTION,
        Collections.singletonList(commodityId),
        Collections.singletonList(update));
  }

  private static GameMarketConditionObservation condition(
      String conditionId, String instanceId, List<String> relatedCommodities) {
    return new GameMarketConditionObservation(
        conditionId, instanceId, "vanilla", relatedCommodities, Collections.<String>emptyList());
  }

  private static PublicMarketSignalBatchV1 onlyBatch(
      Map<String, PublicMarketSignalBatchV1> batches) {
    assertEquals(1, batches.size());
    return batches.values().iterator().next();
  }

  private static TreeSet<String> marketIds(List<PublicMarketSignalV1> signals) {
    TreeSet<String> ids = new TreeSet<String>();
    for (PublicMarketSignalV1 signal : signals) {
      ids.add(signal.marketId());
    }
    return ids;
  }

  private static TreeSet<String> commodityIds(List<PublicMarketSignalV1> signals) {
    TreeSet<String> ids = new TreeSet<String>();
    for (PublicMarketSignalV1 signal : signals) {
      ids.add(signal.relatedCommodityId().orElse(""));
    }
    return ids;
  }

  private static final class Fixture {
    private final GameEconomySnapshot snapshot;
    private final EconomyCompanyProjectionBatchV1 projections;

    private Fixture(GameEconomySnapshot snapshot, EconomyCompanyProjectionBatchV1 projections) {
      this.snapshot = snapshot;
      this.projections = projections;
    }
  }

  private static final class MarketFixture {
    private final String marketId;
    private final List<CommodityFixture> commodities;
    private final List<GameMarketConditionObservation> conditions;

    private MarketFixture(
        String marketId,
        List<CommodityFixture> commodities,
        List<GameMarketConditionObservation> conditions) {
      this.marketId = marketId;
      this.commodities = commodities;
      this.conditions = conditions;
    }
  }

  private static final class CommodityFixture {
    private final String id;
    private final String sourceModId;
    private final int deficit;
    private final int excess;

    private CommodityFixture(String id, String sourceModId, int deficit, int excess) {
      this.id = id;
      this.sourceModId = sourceModId;
      this.deficit = deficit;
      this.excess = excess;
    }
  }
}
