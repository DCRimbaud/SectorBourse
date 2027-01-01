/*
 * 测试职责：验证公开战役事件观察器把多市场价格更新拆成稳定的单市场观察。
 * 边界：使用动态代理模拟公开游戏接口，不加载战役、不启动游戏、不访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventManagerAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventPlugin;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedHashViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblySourceProjectionViewV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

/** 公开市场信号观察器测试。 */
class StarsectorPublicMarketSignalObserverTest {
  @Test
  void publicEventSourceHashRequiresRustProjection() {
    GamePublicEventObservation event =
        new GamePublicEventObservation(
            "listener.player_market_transaction",
            "event-a",
            "signal_attention",
            "market-a",
            "hegemony",
            Collections.singletonList("food"));

    assertThrows(IllegalStateException.class, event::sourceHash);
  }

  @Test
  void expandsOneEventPriceUpdatesIntoStablePerMarketObservations() {
    MarketAPI firstMarket = market("market-a", "hegemony");
    MarketAPI secondMarket = market("market-b", "hegemony");
    CampaignEventPlugin event =
        event(
            "industry_disruption",
            "event-a",
            null,
            Collections.<String>emptyList(),
            Arrays.asList(
                priceUpdate(firstMarket, commodity("ore")),
                priceUpdate(secondMarket, commodity("ore"))));

    List<GamePublicEventObservation> observed = observer().observe(sector(event));

    assertEquals(2, observed.size());
    assertEquals("market-a", observed.get(0).marketId());
    assertEquals("market-b", observed.get(1).marketId());
    assertEquals("event-a", observed.get(0).eventId());
    assertEquals("event-a", observed.get(1).eventId());
    assertEquals(Collections.singletonList("ore"), observed.get(0).relatedCommodityIds());
    assertEquals(Collections.singletonList("ore"), observed.get(1).relatedCommodityIds());
    assertEquals(1, observed.get(0).priceUpdates().size());
    assertEquals(
        GamePriceUpdateObservation.StateV1.EXPENSIVE,
        observed.get(0).priceUpdates().get(0).state());
    assertEquals(1_200_000L, observed.get(0).priceUpdates().get(0).supplyPriceRaw().getAsLong());
    assertEquals(1_500_000L, observed.get(0).priceUpdates().get(0).demandPriceRaw().getAsLong());
    assertTrue(observed.get(0).priceUpdates().get(0).timestamp() > 0L);
    assertNotEquals(observed.get(0).sourceHash(), observed.get(1).sourceHash());
  }

  @Test
  void targetMarketIgnoresPriceUpdatesForOtherMarkets() {
    MarketAPI target = market("market-a", "hegemony");
    MarketAPI unrelated = market("market-b", "hegemony");
    CampaignEventPlugin event =
        event(
            "industry_disruption",
            "event-targeted",
            target,
            Collections.<String>emptyList(),
            Arrays.asList(
                priceUpdate(target, commodity("ore")), priceUpdate(unrelated, commodity("fuel"))));

    List<GamePublicEventObservation> observed = observer().observe(sector(event));

    assertEquals(1, observed.size());
    assertEquals("market-a", observed.get(0).marketId());
    assertEquals(Collections.singletonList("ore"), observed.get(0).relatedCommodityIds());
  }

  @Test
  void priceUpdateFactionBackfillsAnEmptyTargetFaction() {
    MarketAPI target = market("market-a", "");
    MarketAPI updateMarket = market("market-a", "hegemony");
    CampaignEventPlugin event =
        event(
            "industry_disruption",
            "event-faction",
            target,
            Collections.<String>emptyList(),
            Collections.singletonList(priceUpdate(updateMarket, commodity("ore"))));

    List<GamePublicEventObservation> observed = observer().observe(sector(event));

    assertEquals(1, observed.size());
    assertEquals("hegemony", observed.get(0).factionId());
  }

  @Test
  void intelObserverQueriesOnlyTargetedClassIndexesWithoutFullScan() {
    List<Class<?>> requestedClasses = new ArrayList<Class<?>>();
    int[] fullScanCount = new int[] {0};
    SectorAPI sector = sectorWithIntel(null, requestedClasses, fullScanCount);

    List<GamePublicEventObservation> observed =
        new StarsectorPublicIntelObserverV1().observe(sector);

    assertTrue(observed.isEmpty());
    assertEquals(
        Arrays.<Class<?>>asList(
            FleetGroupIntel.class,
            PunitiveExpeditionIntel.class,
            com.fs.starfarer.api.impl.campaign.intel.FactionHostilityIntel.class,
            com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel.class,
            com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel.class,
            com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel.class),
        requestedClasses);
    assertEquals(0, fullScanCount[0]);
    assertEquals(
        "intel_invasion_takeover",
        StarsectorPublicIntelObserverV1.fleetGroupEventType(true, true, true));
    assertEquals(
        "intel_invasion_blockade",
        StarsectorPublicIntelObserverV1.fleetGroupEventType(false, true, true));
    assertEquals(
        "intel_invasion_raid",
        StarsectorPublicIntelObserverV1.fleetGroupEventType(false, false, true));
  }

  @Test
  void managedCampaignEventDeduplicatesIntelForSameTargetMarket() {
    MarketAPI target = market("market-a", "hegemony");
    CampaignEventPlugin campaign =
        event(
            "invasion",
            "event-a",
            target,
            Collections.<String>emptyList(),
            Collections.<CampaignEventPlugin.PriceUpdatePlugin>emptyList());
    SectorAPI sector = sector(campaign);

    List<GamePublicEventObservation> observed =
        observer(
                intelReturning(
                    new GamePublicEventObservation(
                        "intel_invasion_takeover",
                        "intel_fleet_group:test:market-a",
                        "prepare",
                        "market-a",
                        "",
                        Collections.<String>emptyList())))
            .observe(sector);

    assertEquals(1, observed.size());
    assertEquals("event-a", observed.get(0).eventId());
    assertEquals("invasion", observed.get(0).eventType());
  }

  @Test
  void intelForAnotherMarketIsPreservedAlongsideCampaignEvent() {
    MarketAPI campaignTarget = market("market-a", "hegemony");
    CampaignEventPlugin campaign =
        event(
            "invasion",
            "event-a",
            campaignTarget,
            Collections.<String>emptyList(),
            Collections.<CampaignEventPlugin.PriceUpdatePlugin>emptyList());
    SectorAPI sector = sector(campaign);

    List<GamePublicEventObservation> observed =
        observer(
                intelReturning(
                    new GamePublicEventObservation(
                        "intel_invasion_takeover",
                        "intel_fleet_group:test:market-b",
                        "travel",
                        "market-b",
                        "",
                        Collections.<String>emptyList())))
            .observe(sector);

    assertEquals(2, observed.size());
    assertTrue(observed.stream().anyMatch(event -> "market-b".equals(event.marketId())));
  }

  private static StarsectorPublicMarketSignalObserver observer() {
    return new StarsectorPublicMarketSignalObserver(projector());
  }

  private static StarsectorPublicMarketSignalObserver observer(
      StarsectorPublicIntelObserverV1 intelObserver) {
    return new StarsectorPublicMarketSignalObserver(projector(), intelObserver);
  }

  private static GameObservationSourceProjectionV1 projector() {
    return new GameObservationSourceProjectionV1(
        (operation, typedBody, origin, key) -> {
          SxbOp138AssembleEconomyObservationRequestV1T request =
              (SxbOp138AssembleEconomyObservationRequestV1T) typedBody;
          return projectedSourceResponse(
              request.getPriceUpdates().length, request.getEvents().length);
        });
  }

  private static StarsectorPublicIntelObserverV1 intelReturning(
      final GamePublicEventObservation... observations) {
    return new StarsectorPublicIntelObserverV1() {
      @Override
      List<GamePublicEventObservation> observe(SectorAPI sector) {
        return Arrays.asList(observations);
      }
    };
  }

  private static ResponseEnvelopeV1T projectedSourceResponse(int updateCount, int eventCount) {
    SxbEconomyObservationAssemblyProjectedHashViewV1T[] priceUpdates =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T[updateCount];
    for (int index = 0; index < updateCount; index++) {
      priceUpdates[index] = new SxbEconomyObservationAssemblyProjectedHashViewV1T();
      priceUpdates[index].setSourceHash(hash(index));
    }
    SxbEconomyObservationAssemblyProjectedHashViewV1T[] events =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T[eventCount];
    for (int index = 0; index < eventCount; index++) {
      events[index] = new SxbEconomyObservationAssemblyProjectedHashViewV1T();
      events[index].setSourceHash(hash(index + 2));
    }
    SxbEconomyObservationAssemblySourceProjectionViewV1T source =
        new SxbEconomyObservationAssemblySourceProjectionViewV1T();
    source.setIndustries(new sxb.protocol.SxbEconomyObservationAssemblyProjectedIndustryViewV1T[0]);
    source.setCommodities(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    source.setConditions(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    source.setPriceUpdates(priceUpdates);
    source.setEvents(events);
    source.setMarkets(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    SxbOp138AssembleEconomyObservationResultV1T result =
        new SxbOp138AssembleEconomyObservationResultV1T();
    result.setSourceProjection(source);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, LiveStatus.PROJECTED, null, result);
  }

  private static String hash(int index) {
    char[] characters = new char[64];
    Arrays.fill(characters, (char) ('a' + index));
    return new String(characters);
  }

  private static SectorAPI sector(CampaignEventPlugin event) {
    CampaignEventManagerAPI manager =
        proxy(
            CampaignEventManagerAPI.class,
            values("getOngoingEvents", Collections.singletonList(event)));
    return proxy(SectorAPI.class, values("getEventManager", manager));
  }

  private static SectorAPI sectorWithIntel(
      CampaignEventPlugin event, List<Class<?>> requestedClasses, int[] fullScanCount) {
    CampaignEventManagerAPI eventManager =
        proxy(
            CampaignEventManagerAPI.class,
            values(
                "getOngoingEvents",
                event == null
                    ? Collections.<CampaignEventPlugin>emptyList()
                    : Collections.singletonList(event)));
    IntelManagerAPI intelManager = intelManager(requestedClasses, fullScanCount);
    Map<String, Object> values = new HashMap<String, Object>();
    values.put("getEventManager", eventManager);
    values.put("getIntelManager", intelManager);
    return proxy(SectorAPI.class, values);
  }

  private static IntelManagerAPI intelManager(
      final List<Class<?>> requestedClasses, final int[] fullScanCount) {
    InvocationHandler handler =
        new InvocationHandler() {
          @Override
          public Object invoke(Object proxy, Method method, Object[] arguments) {
            if ("equals".equals(method.getName()) && arguments != null && arguments.length == 1) {
              return proxy == arguments[0];
            }
            if ("hashCode".equals(method.getName())) {
              return System.identityHashCode(proxy);
            }
            if ("toString".equals(method.getName())) {
              return "Proxy(IntelManagerAPI)";
            }
            if ("getIntel".equals(method.getName())) {
              if (arguments == null || arguments.length == 0) {
                fullScanCount[0]++;
                return Collections.<IntelInfoPlugin>emptyList();
              }
              if (arguments.length == 1 && arguments[0] instanceof Class<?>) {
                requestedClasses.add((Class<?>) arguments[0]);
              }
              return Collections.<IntelInfoPlugin>emptyList();
            }
            return defaultValue(method.getReturnType());
          }
        };
    return IntelManagerAPI.class.cast(
        Proxy.newProxyInstance(
            IntelManagerAPI.class.getClassLoader(),
            new Class<?>[] {IntelManagerAPI.class},
            handler));
  }

  private static CampaignEventPlugin event(
      String eventType,
      String eventId,
      MarketAPI targetMarket,
      List<String> relatedCommodities,
      List<CampaignEventPlugin.PriceUpdatePlugin> updates) {
    Map<String, Object> values = new HashMap<String, Object>();
    values.put("getEventType", eventType);
    values.put("getId", eventId);
    values.put("getStageIdForLikely", "");
    values.put("getStageIdForPossible", "");
    values.put("getEventTarget", targetMarket == null ? null : target(targetMarket));
    values.put("getRelatedCommodities", relatedCommodities);
    values.put("getPriceUpdates", updates);
    return proxy(CampaignEventPlugin.class, values);
  }

  private static com.fs.starfarer.api.campaign.events.CampaignEventTarget target(MarketAPI market) {
    return new com.fs.starfarer.api.campaign.events.CampaignEventTarget(market);
  }

  private static CampaignEventPlugin.PriceUpdatePlugin priceUpdate(
      MarketAPI market, CommodityOnMarketAPI commodity) {
    Map<String, Object> values = new HashMap<String, Object>();
    values.put("getMarket", market);
    values.put("getCommodity", commodity);
    values.put("getType", CampaignEventPlugin.PriceUpdatePlugin.PriceType.EXPENSIVE);
    values.put("getSupplyPrice", 120f);
    values.put("getDemandPrice", 150f);
    values.put("getDemand", 500f);
    values.put("getAvailable", 200f);
    values.put("getTimestamp", 42L);
    return proxy(CampaignEventPlugin.PriceUpdatePlugin.class, values);
  }

  private static MarketAPI market(String marketId, String factionId) {
    Map<String, Object> values = new HashMap<String, Object>();
    values.put("getId", marketId);
    values.put("getFactionId", factionId);
    values.put("getFaction", faction(factionId));
    MarketAPI market = proxy(MarketAPI.class, values);
    Map<String, Object> entityValues = values("getMarket", market);
    entityValues.put(
        "getContainingLocation", proxy(LocationAPI.class, new HashMap<String, Object>()));
    values.put("getPrimaryEntity", proxy(SectorEntityToken.class, entityValues));
    return market;
  }

  private static FactionAPI faction(String factionId) {
    return proxy(FactionAPI.class, values("getId", factionId));
  }

  private static CommodityOnMarketAPI commodity(String commodityId) {
    return proxy(CommodityOnMarketAPI.class, values("getId", commodityId));
  }

  private static Map<String, Object> values(String method, Object value) {
    Map<String, Object> result = new HashMap<String, Object>();
    result.put(method, value);
    return result;
  }

  private static <T> T proxy(Class<T> type, Map<String, Object> values) {
    InvocationHandler handler =
        new InvocationHandler() {
          @Override
          public Object invoke(Object proxy, Method method, Object[] arguments) {
            if ("equals".equals(method.getName()) && arguments != null && arguments.length == 1) {
              return proxy == arguments[0];
            }
            if ("hashCode".equals(method.getName())) {
              return System.identityHashCode(proxy);
            }
            if ("toString".equals(method.getName())) {
              return "Proxy(" + type.getSimpleName() + ")";
            }
            if (values.containsKey(method.getName())) {
              return values.get(method.getName());
            }
            return defaultValue(method.getReturnType());
          }
        };
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }

  private static Object defaultValue(Class<?> type) {
    if (!type.isPrimitive()) {
      return null;
    }
    if (type == boolean.class) {
      return false;
    }
    if (type == char.class) {
      return '\0';
    }
    if (type == byte.class) {
      return (byte) 0;
    }
    if (type == short.class) {
      return (short) 0;
    }
    if (type == int.class) {
      return 0;
    }
    if (type == long.class) {
      return 0L;
    }
    if (type == float.class) {
      return 0f;
    }
    if (type == double.class) {
      return 0d;
    }
    return null;
  }
}
