/*
 * 测试职责：验证钱包观察端通过 ABI152 冻结传输返回 fractional/credit-limit/clock-unavailable，
 * 并锁定宿主接线不再触发旧 Java 构造器对 FRACTIONAL_CREDITS/CREDIT_LIMIT_EXCEEDED 的拒绝。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import org.sectorbourse.contracts.wallet.WalletObservationTestSupportV1;

class StarsectorPlayerWalletObserverTest {
  static {
    WalletObservationTestSupportV1.bind();
  }

  private static final long QUANTUM = 10_000L;
  private static final WalletCreditLimitPolicyV1 POLICY =
      new WalletCreditLimitPolicyV1("wallet-credit-limit-v1", true, Long.MAX_VALUE);

  @Test
  void fractionalCreditsRemainExplicitUnavailableEvidence() {
    StarsectorPlayerWalletObserver observer =
        new StarsectorPlayerWalletObserver(QUANTUM, POLICY, (policy, balance) -> true);

    GameWalletObservation observation = observer.observe(sector(100.5f, 218L, 3, 14));

    assertEquals(GameWalletObservation.Status.UNAVAILABLE, observation.status());
    assertEquals(GameWalletObservation.Issue.FRACTIONAL_CREDITS, observation.issue());
    assertEquals(78_553L, observation.gameDay().getAsLong());
    assertEquals("218-3-14", observation.gameDate());
    assertEquals(
        "adcde9bbfcc4bdd8f72347d235a41c7c516039657e6bc4ab8dedba2daff6f6ee",
        observation.sourceHash());
    assertFalse(observation.minorUnits().isPresent());
  }

  @Test
  void creditLimitRejectionRemainsExplicitUnavailableEvidence() {
    StarsectorPlayerWalletObserver observer =
        new StarsectorPlayerWalletObserver(QUANTUM, POLICY, (policy, balance) -> false);

    GameWalletObservation observation = observer.observe(sector(100.0f, 218L, 3, 14));

    assertEquals(GameWalletObservation.Status.UNAVAILABLE, observation.status());
    assertEquals(GameWalletObservation.Issue.CREDIT_LIMIT_EXCEEDED, observation.issue());
    assertEquals(
        "d6d466da95005076bf93fda123f6cf4a35a249625fd17d384edce2de13640e08",
        observation.sourceHash());
    assertFalse(observation.minorUnits().isPresent());
  }

  @Test
  void missingClockProducesHashWithoutInventedDayOrDate() {
    StarsectorPlayerWalletObserver observer =
        new StarsectorPlayerWalletObserver(QUANTUM, POLICY, (policy, balance) -> true);
    SectorAPI sector =
        (SectorAPI)
            Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(),
                new Class<?>[] {SectorAPI.class},
                (proxy, method, args) ->
                    "getClock".equals(method.getName()) ? null : objectMethod(proxy, method, args));

    GameWalletObservation observation = observer.observe(sector);

    assertEquals(GameWalletObservation.Status.UNAVAILABLE, observation.status());
    assertEquals(GameWalletObservation.Issue.CLOCK_UNAVAILABLE, observation.issue());
    assertFalse(observation.gameDay().isPresent());
    assertEquals("", observation.gameDate());
    assertEquals(
        "6d22f1606bbd8762a20dae697137d119a6290918e79fc982e5e39d71a0cdb2b9",
        observation.sourceHash());
    assertTrue(observation.rawCreditsText().isEmpty());
  }

  private static SectorAPI sector(float credits, long cycle, int month, int day) {
    CampaignClockAPI clock =
        proxy(
            CampaignClockAPI.class,
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "getCycle":
                  return Integer.valueOf((int) cycle);
                case "getMonth":
                  return month;
                case "getDay":
                  return day;
                default:
                  return objectMethod(proxy, method, args);
              }
            });
    ScriptedCredits value = new ScriptedCredits(credits);
    CargoAPI cargo =
        proxy(
            CargoAPI.class,
            (proxy, method, args) ->
                "getCredits".equals(method.getName()) ? value : objectMethod(proxy, method, args));
    CampaignFleetAPI fleet =
        proxy(
            CampaignFleetAPI.class,
            (proxy, method, args) ->
                "getCargo".equals(method.getName()) ? cargo : objectMethod(proxy, method, args));
    return proxy(
        SectorAPI.class,
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getClock":
              return clock;
            case "getPlayerFleet":
              return fleet;
            default:
              return objectMethod(proxy, method, args);
          }
        });
  }

  @SuppressWarnings("unchecked")
  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return (T)
        Proxy.newProxyInstance(
            StarsectorPlayerWalletObserverTest.class.getClassLoader(),
            new Class<?>[] {type},
            handler);
  }

  private static Object objectMethod(Object proxy, Method method, Object[] args) throws Throwable {
    if ("toString".equals(method.getName())) {
      return proxy.getClass().getName();
    }
    if ("hashCode".equals(method.getName())) {
      return Integer.valueOf(System.identityHashCode(proxy));
    }
    if ("equals".equals(method.getName())) {
      return Boolean.valueOf(proxy == args[0]);
    }
    return null;
  }

  private static final class ScriptedCredits extends MutableValue {
    private final float value;

    ScriptedCredits(float value) {
      super(value);
      this.value = value;
    }

    @Override
    public float get() {
      return value;
    }
  }
}
