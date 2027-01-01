/*
 * 测试职责：验证移动市场只依据公开宿主关系识别，并且关系读取失败时保守判为非移动。
 * 边界：只使用接口代理，不启动游戏、不访问游戏存档或真实经济对象。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class StarsectorEconomyObserverMobileMarketTest {
  @Test
  void fleetAsPrimaryEntityIsRecognizedWithoutAnyModIdentity() {
    CampaignFleetAPI fleet =
        proxy(CampaignFleetAPI.class, StarsectorEconomyObserverMobileMarketTest::defaultValue);
    MarketAPI market = market(fleet, false, false);
    SectorAPI sector = sector(null);

    assertTrue(StarsectorEconomyObserver.isMobileMarket(sector, market));
  }

  @Test
  void playerOwnedMarketDirectlyHeldByPlayerFleetIsRecognizedAfterAnchorRewrite() {
    SectorEntityToken anchor =
        proxy(SectorEntityToken.class, StarsectorEconomyObserverMobileMarketTest::defaultValue);
    MarketAPI market = market(anchor, true, false);
    CampaignFleetAPI playerFleet =
        proxy(
            CampaignFleetAPI.class,
            (proxy, method, args) -> {
              if ("getMarket".equals(method.getName())) {
                return market;
              }
              return defaultValue(proxy, method, args);
            });
    SectorAPI sector = sector(playerFleet);

    assertTrue(StarsectorEconomyObserver.isMobileMarket(sector, market));
  }

  @Test
  void planetBackedFixedMarketAndNonPlayerFleetRelationAreNotMobile() {
    SectorEntityToken planet =
        proxy(SectorEntityToken.class, StarsectorEconomyObserverMobileMarketTest::defaultValue);
    MarketAPI fixedMarket = market(planet, false, false);
    MarketAPI otherMarket = market(planet, false, false);
    CampaignFleetAPI playerFleet =
        proxy(
            CampaignFleetAPI.class,
            (proxy, method, args) -> {
              if ("getMarket".equals(method.getName())) {
                return otherMarket;
              }
              return defaultValue(proxy, method, args);
            });

    assertFalse(StarsectorEconomyObserver.isMobileMarket(sector(playerFleet), fixedMarket));
    assertFalse(
        StarsectorEconomyObserver.isMobileMarket(
            sector(playerFleet), market(planet, false, false)));
  }

  @Test
  void failingHostRelationFailsClosedInsteadOfGuessing() {
    MarketAPI unreadable = market(null, true, true);
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorEconomyObserver.isMobileMarket(sector(null), unreadable));
    assertFalse(StarsectorEconomyObserver.isMobileMarket(null, unreadable));
    assertFalse(StarsectorEconomyObserver.isMobileMarket(sector(null), null));
  }

  @Test
  void incrementalCaptureRejectsWorkerThreadBeforeAnyGameApiOrGlobalAccess() throws Exception {
    StarsectorEconomyObserver.MarketDayCaptureSessionV1 session =
        new StarsectorEconomyObserver().beginIncrementalMarketDayCapture(sector(null));
    assertThrows(IllegalStateException.class, session::rawCapture);

    AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
    Thread worker =
        new Thread(
            () -> {
              try {
                session.step(Long.MAX_VALUE);
              } catch (Throwable caught) {
                failure.set(caught);
              }
            });
    worker.start();
    worker.join(5_000L);

    assertTrue(failure.get() instanceof IllegalStateException);
    assertTrue(failure.get().getMessage().contains("campaign owner thread"));
  }

  private static MarketAPI market(
      SectorEntityToken primary, boolean playerOwned, boolean throwOnPrimary) {
    return proxy(
        MarketAPI.class,
        (proxy, method, args) -> {
          if ("getPrimaryEntity".equals(method.getName())) {
            if (throwOnPrimary) {
              throw new IllegalStateException("unreadable primary");
            }
            return primary;
          }
          if ("isPlayerOwned".equals(method.getName())) {
            return Boolean.valueOf(playerOwned);
          }
          return defaultValue(proxy, method, args);
        });
  }

  private static SectorAPI sector(CampaignFleetAPI playerFleet) {
    return proxy(
        SectorAPI.class,
        (proxy, method, args) -> {
          if ("getPlayerFleet".equals(method.getName())) {
            return playerFleet;
          }
          return defaultValue(proxy, method, args);
        });
  }

  private static Object defaultValue(Object proxy, Method method, Object[] arguments) {
    Class<?> type = method.getReturnType();
    if (!type.isPrimitive()) {
      return null;
    }
    if (type == boolean.class) {
      return Boolean.FALSE;
    }
    if (type == char.class) {
      return Character.valueOf('\0');
    }
    if (type == byte.class) {
      return Byte.valueOf((byte) 0);
    }
    if (type == short.class) {
      return Short.valueOf((short) 0);
    }
    if (type == int.class) {
      return Integer.valueOf(0);
    }
    if (type == long.class) {
      return Long.valueOf(0L);
    }
    if (type == float.class) {
      return Float.valueOf(0F);
    }
    if (type == double.class) {
      return Double.valueOf(0D);
    }
    return null;
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }
}
