/*
 * 测试职责：验证市场条件观察器保留实例 token、来源、标签和相关商品，并拒绝缺失实例身份。
 * 边界：使用动态代理模拟公开 API，不加载战役、不启动游戏、不读取正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionPlugin;
import com.fs.starfarer.api.characters.MarketConditionSpecAPI;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationConditionRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedHashViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblySourceProjectionViewV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

/** 市场条件公开观察器测试。 */
class StarsectorMarketConditionObserverTest {
  @Test
  void preservesStableConditionIdentityAndRelatedCommodities() {
    MarketConditionAPI condition =
        condition(
            "event_food_shortage",
            "foodshortage_b44c3",
            "indevo",
            Arrays.asList("food", "organics"),
            Arrays.asList("event", "shortage"));
    MarketAPI market =
        proxy(MarketAPI.class, values("getConditions", Collections.singletonList(condition)));

    List<GameMarketConditionObservation> observed =
        new StarsectorMarketConditionObserver(projectionReturning(fixtureHash(1))).observe(market);

    assertEquals(1, observed.size());
    assertEquals("event_food_shortage", observed.get(0).conditionId());
    assertEquals("foodshortage_b44c3", observed.get(0).instanceId());
    assertEquals("indevo", observed.get(0).sourceModId());
    assertEquals("event food shortage", observed.get(0).displayName());
    assertEquals(Arrays.asList("food", "organics"), observed.get(0).relatedCommodityIds());
    assertEquals(Arrays.asList("event", "shortage"), observed.get(0).tags());
  }

  @Test
  void missingInstanceTokenAndUnreadableConditionAreSkippedIndependently() {
    MarketConditionAPI valid =
        condition(
            "recent_unrest",
            "unrest_a",
            null,
            Collections.<String>emptyList(),
            Collections.<String>emptyList());
    MarketConditionAPI missingToken =
        condition(
            "recent_unrest",
            "",
            null,
            Collections.<String>emptyList(),
            Collections.<String>emptyList());
    MarketAPI market =
        proxy(MarketAPI.class, values("getConditions", Arrays.asList(missingToken, null, valid)));

    List<GameMarketConditionObservation> observed =
        new StarsectorMarketConditionObserver(projectionReturning(fixtureHash(2))).observe(market);

    assertEquals(1, observed.size());
    assertEquals("unrest_a", observed.get(0).instanceId());
    assertEquals(StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID, observed.get(0).sourceModId());
  }

  @Test
  void sourceHashChangesWhenRelatedCommodityEvidenceChanges() {
    MarketConditionAPI first =
        condition(
            "event_trade_disruption",
            "trade_a",
            "vanilla",
            Collections.singletonList("ore"),
            Collections.<String>emptyList());
    MarketConditionAPI second =
        condition(
            "event_trade_disruption",
            "trade_a",
            "vanilla",
            Collections.singletonList("fuel"),
            Collections.<String>emptyList());

    GameMarketConditionObservation firstObservation =
        new StarsectorMarketConditionObserver(projectionReturning(fixtureHash(3)))
            .observe(
                proxy(MarketAPI.class, values("getConditions", Collections.singletonList(first))))
            .get(0);
    AtomicReference<SxbEconomyObservationAssemblyObservationConditionRequestV1T> secondRequest =
        new AtomicReference<SxbEconomyObservationAssemblyObservationConditionRequestV1T>();
    GameObservationSourceProjectionV1 projector =
        new GameObservationSourceProjectionV1(
            (operation, typedBody, origin, key) -> {
              secondRequest.set(
                  ((sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T) typedBody)
                      .getConditions()[0]);
              return conditionProjectionResponse(fixtureHash(4));
            });
    GameMarketConditionObservation secondObservation =
        new StarsectorMarketConditionObserver(projector)
            .observe(
                proxy(MarketAPI.class, values("getConditions", Collections.singletonList(second))))
            .get(0);

    assertNotEquals(firstObservation.sourceHash(), secondObservation.sourceHash());
    assertEquals(
        Collections.singletonList("fuel"),
        Arrays.asList(secondRequest.get().getRelatedCommodityIds()));
  }

  private static GameObservationSourceProjectionV1 projectionReturning(String sourceHash) {
    LiveRuntimeTypedCallV1 call =
        (operation, typedBody, origin, key) -> conditionProjectionResponse(sourceHash);
    return new GameObservationSourceProjectionV1(call);
  }

  private static String fixtureHash(int seed) {
    char value = (char) ('a' + seed);
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static ResponseEnvelopeV1T conditionProjectionResponse(String sourceHash) {
    SxbEconomyObservationAssemblyProjectedHashViewV1T condition =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T();
    condition.setSourceHash(sourceHash);
    SxbEconomyObservationAssemblySourceProjectionViewV1T source =
        new SxbEconomyObservationAssemblySourceProjectionViewV1T();
    source.setIndustries(new sxb.protocol.SxbEconomyObservationAssemblyProjectedIndustryViewV1T[0]);
    source.setCommodities(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    source.setConditions(new SxbEconomyObservationAssemblyProjectedHashViewV1T[] {condition});
    source.setPriceUpdates(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    source.setEvents(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    source.setMarkets(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    SxbOp138AssembleEconomyObservationResultV1T result =
        new SxbOp138AssembleEconomyObservationResultV1T();
    result.setSourceProjection(source);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, LiveStatus.PROJECTED, null, result);
  }

  private static MarketConditionAPI condition(
      String conditionId,
      String instanceId,
      String sourceModId,
      List<String> relatedCommodities,
      List<String> tags) {
    Map<String, Object> specValues = values("getTags", new TreeSet<String>(tags));
    specValues.put("getName", conditionId.replace('_', ' '));
    specValues.put(
        "getSourceMod",
        sourceModId == null ? null : proxy(ModSpecAPI.class, values("getId", sourceModId)));
    MarketConditionSpecAPI spec = proxy(MarketConditionSpecAPI.class, specValues);
    MarketConditionPlugin plugin =
        proxy(MarketConditionPlugin.class, values("getRelatedCommodities", relatedCommodities));
    Map<String, Object> values = new HashMap<String, Object>();
    values.put("getId", conditionId);
    values.put("getIdForPluginModifications", instanceId);
    values.put("getSpec", spec);
    values.put("getPlugin", plugin);
    return proxy(MarketConditionAPI.class, values);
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
