/*
 * 测试职责：验证 Starsector 钱包薄适配器按 Rust 冻结的前后余额边界执行一次 set(float)，
 * 并在新实例/重载后仅凭余额边界证明同 token 已应用而不再次写入。
 * 边界：使用接口代理和 MutableValue 子类，不加载 DLL、不访问正式存档或启动游戏。
 */
package org.sectorbourse.adapters.starsector.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletCreditLimitPolicyV1;
import org.sectorbourse.contracts.wallet.WalletObservationTestSupportV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1.ApplyResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1.ApplyStatusV1;

class StarsectorWalletPortTest {
  static {
    WalletObservationTestSupportV1.bind();
  }

  private static final String ACCOUNT = "player";
  private static final WalletCreditLimitPolicyV1 TEST_POLICY =
      new WalletCreditLimitPolicyV1("wallet-credit-limit-v1", true, 9_223_372_036_854_770_000L);

  @Test
  void observeAndStableTokenApplyUseOneExactWholeCreditMutation() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    StarsectorWalletPort port = newPort(sectorWith(credits));

    assertEquals(credits(100L), port.observeExactBalance());
    ApplyResultV1 first =
        port.applyExactOnce(
            ACCOUNT, credits(100L), credits(75L), credits(25L).negated(), "wallet-idem-a", "a-1");
    ApplyResultV1 replay =
        port.applyExactOnce(
            ACCOUNT, credits(100L), credits(75L), credits(25L).negated(), "wallet-idem-a", "a-2");
    ApplyResultV1 conflict =
        port.applyExactOnce(
            ACCOUNT, credits(75L), credits(55L), credits(20L).negated(), "wallet-idem-a", "a-3");

    assertEquals(ApplyStatusV1.APPLIED, first.status());
    assertFalse(first.replayed());
    assertEquals(ApplyStatusV1.APPLIED, replay.status());
    assertTrue(replay.replayed());
    assertEquals(ApplyStatusV1.UNKNOWN, conflict.status());
    assertEquals("wallet-idempotency-conflict", conflict.diagnosticCode());
    assertEquals(1, credits.setCalls());
    assertEquals(credits(75L), port.observeExactBalance());
  }

  @Test
  void explicitPreMutationFailuresDoNotCallSet() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    StarsectorWalletPort port = newPort(sectorWith(credits));

    ApplyResultV1 staleBalance =
        port.applyExactOnce(
            ACCOUNT, credits(99L), credits(74L), credits(25L).negated(), "token-1", "attempt-1");
    ApplyResultV1 zero =
        port.applyExactOnce(
            ACCOUNT, credits(100L), credits(100L), Money.zero(), "token-2", "attempt-2");
    ApplyResultV1 wrongAccount =
        port.applyExactOnce(
            "other", credits(100L), credits(99L), credits(1L).negated(), "token-3", "attempt-3");
    ApplyResultV1 fractional =
        port.applyExactOnce(
            ACCOUNT,
            credits(100L),
            Money.ofMinorUnits(credits(100L).minorUnits() - 1L),
            Money.ofMinorUnits(-1L),
            "token-4",
            "attempt-4");
    ApplyResultV1 openBounds =
        port.applyExactOnce(
            ACCOUNT, credits(100L), credits(80L), credits(10L).negated(), "token-5", "attempt-5");

    assertEquals(ApplyStatusV1.UNKNOWN, staleBalance.status());
    assertEquals("wallet-balance-conflict", staleBalance.diagnosticCode());
    assertEquals(ApplyStatusV1.NOT_APPLIED, zero.status());
    assertEquals("wallet-zero-delta", zero.diagnosticCode());
    assertEquals(ApplyStatusV1.NOT_APPLIED, wrongAccount.status());
    assertEquals("wallet-account-mismatch", wrongAccount.diagnosticCode());
    assertEquals(ApplyStatusV1.NOT_APPLIED, fractional.status());
    assertEquals("wallet-non-whole-credit-delta", fractional.diagnosticCode());
    assertEquals(ApplyStatusV1.NOT_APPLIED, openBounds.status());
    assertEquals("wallet-inconsistent-balance-bounds", openBounds.diagnosticCode());
    assertEquals(0, credits.setCalls());
    assertEquals(credits(100L), credits.current());
  }

  @Test
  void mutationExceptionOrPostMismatchIsUnknownAndNeverCachedAsApplied() {
    ScriptedCredits throwing = new ScriptedCredits(100L);
    throwing.throwOnSet = true;
    StarsectorWalletPort throwingPort = newPort(sectorWith(throwing));
    ApplyResultV1 unknown =
        throwingPort.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(90L),
            credits(10L).negated(),
            "token-unknown",
            "attempt-unknown");
    assertEquals(ApplyStatusV1.UNKNOWN, unknown.status());
    assertEquals("wallet-mutation-result-unknown", unknown.diagnosticCode());
    assertEquals(1, throwing.setCalls());

    ScriptedCredits mismatched = new ScriptedCredits(100L);
    mismatched.corruptSetDeltaWholeCredits = 5L;
    StarsectorWalletPort mismatchedPort = newPort(sectorWith(mismatched));
    ApplyResultV1 postMismatch =
        mismatchedPort.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(90L),
            credits(10L).negated(),
            "token-mismatch",
            "attempt-mismatch");
    assertEquals(ApplyStatusV1.UNKNOWN, postMismatch.status());
    assertEquals("wallet-post-balance-mismatch", postMismatch.diagnosticCode());
    assertEquals(credits(95L), mismatched.current());
  }

  @Test
  void offThreadObservationAndMutationFailClosedBeforeSet() throws Exception {
    ScriptedCredits credits = new ScriptedCredits(100L);
    StarsectorWalletPort port = newPort(sectorWith(credits));
    ExecutorService other = Executors.newSingleThreadExecutor();
    try {
      Future<Class<?>> observeFailure =
          other.submit(
              () -> {
                try {
                  port.observeExactBalance();
                  return null;
                } catch (RuntimeException failure) {
                  return failure.getClass();
                }
              });
      Future<ApplyResultV1> apply =
          other.submit(
              () ->
                  port.applyExactOnce(
                      ACCOUNT,
                      credits(100L),
                      credits(99L),
                      credits(1L).negated(),
                      "token-thread",
                      "attempt-thread"));
      assertEquals(WalletHostPortV1.ObservationException.class, observeFailure.get());
      assertEquals(ApplyStatusV1.NOT_APPLIED, apply.get().status());
      assertEquals("wallet-thread-mismatch", apply.get().diagnosticCode());
      assertEquals(0, credits.setCalls());
    } catch (ExecutionException failure) {
      throw new AssertionError(failure.getCause());
    } finally {
      other.shutdownNow();
    }
  }

  @Test
  void observationRejectsFractionalWholeCreditBalance() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    credits.fractionalWholeCredits = 0.5f;
    StarsectorWalletPort port = newPort(sectorWith(credits));

    WalletHostPortV1.ObservationException failure =
        assertThrows(WalletHostPortV1.ObservationException.class, port::observeExactBalance);
    assertEquals("wallet-non-whole-credit-balance", failure.diagnosticCode());
  }

  @Test
  void newPortAfterUnknownReplaysFromExpectedAfterBoundaryWithoutSecondSet() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    credits.throwAfterMutationOnSet = true;
    StarsectorWalletPort firstLife = newPort(sectorWith(credits));
    ApplyResultV1 unknown =
        firstLife.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(75L),
            credits(25L).negated(),
            "wallet-idem-reload",
            "attempt-reload-1");
    assertEquals(ApplyStatusV1.UNKNOWN, unknown.status());
    assertEquals(credits(75L), credits.current());
    assertEquals(1, credits.setCalls());

    StarsectorWalletPort reloaded = newPort(sectorWith(credits));
    ApplyResultV1 replay =
        reloaded.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(75L),
            credits(25L).negated(),
            "wallet-idem-reload",
            "attempt-reload-2");
    assertEquals(ApplyStatusV1.APPLIED, replay.status());
    assertTrue(replay.replayed());
    assertEquals(1, credits.setCalls());
    assertEquals(credits(75L), credits.current());
  }

  @Test
  void balanceOutsideFrozenBoundsFailsClosedWithoutSet() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    credits.setBalance(95L);
    StarsectorWalletPort port = newPort(sectorWith(credits));

    ApplyResultV1 conflict =
        port.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(75L),
            credits(25L).negated(),
            "wallet-idem-conflict",
            "attempt-conflict");

    assertEquals(ApplyStatusV1.UNKNOWN, conflict.status());
    assertEquals("wallet-balance-conflict", conflict.diagnosticCode());
    assertEquals(0, credits.setCalls());
    assertEquals(credits(95L), credits.current());
  }

  @Test
  void rustCreditLimitRejectionBlocksObserveAndMutationBeforeSet() {
    ScriptedCredits credits = new ScriptedCredits(100L);
    StarsectorWalletPort port =
        new StarsectorWalletPort(
            sectorWith(credits), ACCOUNT, TEST_POLICY, (policy, balance) -> false);

    WalletHostPortV1.ObservationException observation =
        assertThrows(WalletHostPortV1.ObservationException.class, port::observeExactBalance);
    ApplyResultV1 mutation =
        port.applyExactOnce(
            ACCOUNT,
            credits(100L),
            credits(75L),
            credits(25L).negated(),
            "wallet-limit-token",
            "wallet-limit-attempt");

    assertEquals("wallet-credit-limit-exceeded", observation.diagnosticCode());
    assertEquals(ApplyStatusV1.NOT_APPLIED, mutation.status());
    assertEquals("wallet-credit-limit-exceeded", mutation.diagnosticCode());
    assertEquals(0, credits.setCalls());
    assertEquals(credits(100L), credits.current());
  }

  private static StarsectorWalletPort newPort(SectorAPI sector) {
    return new StarsectorWalletPort(sector, ACCOUNT, TEST_POLICY, (policy, balance) -> true);
  }

  private static SectorAPI sectorWith(ScriptedCredits credits) {
    CargoAPI cargo =
        proxy(
            CargoAPI.class,
            (proxy, method, args) -> {
              if ("getCredits".equals(method.getName())) {
                return credits;
              }
              return objectMethod(proxy, method, args);
            });
    CampaignFleetAPI fleet =
        proxy(
            CampaignFleetAPI.class,
            (proxy, method, args) -> {
              if ("getCargo".equals(method.getName())) {
                return cargo;
              }
              return objectMethod(proxy, method, args);
            });
    return proxy(
        SectorAPI.class,
        (proxy, method, args) -> {
          if ("getPlayerFleet".equals(method.getName())) {
            return fleet;
          }
          return objectMethod(proxy, method, args);
        });
  }

  @SuppressWarnings("unchecked")
  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return (T)
        Proxy.newProxyInstance(
            StarsectorWalletPortTest.class.getClassLoader(), new Class<?>[] {type}, handler);
  }

  private static Object objectMethod(Object proxy, Method method, Object[] args) {
    if ("toString".equals(method.getName())) {
      return "StarsectorWalletPortTestProxy";
    }
    if ("hashCode".equals(method.getName())) {
      return Integer.valueOf(System.identityHashCode(proxy));
    }
    if ("equals".equals(method.getName())) {
      return Boolean.valueOf(proxy == args[0]);
    }
    throw new UnsupportedOperationException(method.getName());
  }

  private static Money credits(long wholeCredits) {
    return Money.ofCredits(wholeCredits);
  }

  private static final class ScriptedCredits extends MutableValue {
    private float value;
    private int setCalls;
    private boolean throwOnSet;
    private boolean throwAfterMutationOnSet;
    private long corruptSetDeltaWholeCredits;
    private float fractionalWholeCredits;

    private ScriptedCredits(long wholeCredits) {
      super((float) wholeCredits);
      this.value = (float) wholeCredits;
    }

    @Override
    public float get() {
      return value + fractionalWholeCredits;
    }

    @Override
    public void set(float newValue) {
      setCalls++;
      if (throwOnSet) {
        throw new IllegalStateException("injected wallet mutation failure");
      }
      value = newValue + (float) corruptSetDeltaWholeCredits;
      if (throwAfterMutationOnSet) {
        throw new IllegalStateException("injected post-mutation failure");
      }
    }

    private int setCalls() {
      return setCalls;
    }

    private void setBalance(long wholeCredits) {
      value = (float) wholeCredits;
    }

    private Money current() {
      return Money.ofCredits((long) value);
    }
  }
}
