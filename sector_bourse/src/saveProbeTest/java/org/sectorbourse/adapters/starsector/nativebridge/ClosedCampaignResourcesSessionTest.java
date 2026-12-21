/*
 * 职责：验证关闭的战役 native client 会阻断迟到钱包动作与持久化写入，避免旧会话触碰新会话资源。
 * 边界：只使用注入式内存 Transport、丢弃式 map 和记账端口，不加载 DLL、不访问游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1.RustWalletShortTransactionExecutorV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.SaveOutcomeV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustHostRuntimePersistenceV1.SaveStatusV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;

class ClosedCampaignResourcesSessionTest {
  private static final String GENERATION = "0000000001";
  private static final String INITIAL_HASH = repeat('a');
  private static final String SNAPSHOT_KEY = StarsectorSingleKeySnapshotStoreV1.SNAPSHOT_KEY;

  @Test
  void closedSessionRejectsLateWalletAndSnapshotWritesBeforeTransportOrStore() {
    MemoryTransport transport = new MemoryTransport();
    LiveRuntimeClientV1 client =
        LiveRuntimeClientV1.bootstrapHostRuntimeClient("{}", transport.proxy());
    RustAuthoritativeCashSessionV1 cashSession =
        RustAuthoritativeCashSessionV1.wrapLiveRuntimeClient(client);
    RecordingWalletHost wallet = new RecordingWalletHost();
    RustWalletShortTransactionExecutorV1 executor =
        new RustWalletShortTransactionExecutorV1(cashSession, wallet, "player");
    CountingMap persistentData = new CountingMap();
    persistentData.put(SNAPSHOT_KEY, "new-session-snapshot");
    persistentData.resetPuts();
    RustHostRuntimePersistenceV1 persistence =
        new RustHostRuntimePersistenceV1(
            new StarsectorSingleKeySnapshotStoreV1(persistentData), transport.proxy());

    cashSession.close();
    cashSession.close();

    assertTrue(cashSession.isClosed());
    assertTrue(client.isClosed());
    assertEquals(1, transport.closeCalls);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            executor.execute(
                WalletShortTransactionModeV1.DEPOSIT, Money.ofCredits(10L), "late-old-wallet"));
    assertEquals(0, wallet.applyCalls);
    assertEquals(1, wallet.observeCalls);
    assertEquals(1, transport.closeCalls);

    SaveOutcomeV1 save = persistence.save(client);
    assertEquals(SaveStatusV1.REJECTED, save.status());
    assertFalse(save.exported().isPresent());
    assertEquals(0, persistentData.putCalls);
    assertEquals("new-session-snapshot", persistentData.get(SNAPSHOT_KEY));
    assertEquals(0, transport.exportCalls);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static final class RecordingWalletHost implements WalletHostPortV1 {
    private int observeCalls;
    private int applyCalls;

    @Override
    public Money observeExactBalance() {
      observeCalls++;
      return Money.ofCredits(100L);
    }

    @Override
    public ApplyResultV1 applyExactOnce(
        String accountId,
        Money expectedBalanceBefore,
        Money expectedBalanceAfter,
        Money expectedWalletDelta,
        String idempotencyToken,
        String attemptId) {
      applyCalls++;
      return ApplyResultV1.applied(false);
    }
  }

  private static final class CountingMap extends LinkedHashMap<String, Object> {
    private static final long serialVersionUID = 1L;
    private int putCalls;

    @Override
    public Object put(String key, Object value) {
      putCalls++;
      return super.put(key, value);
    }

    private void resetPuts() {
      putCalls = 0;
    }
  }

  private static final class MemoryTransport implements java.lang.reflect.InvocationHandler {
    private final AtomicInteger proxyCalls = new AtomicInteger();
    private int closeCalls;
    private int exportCalls;

    LiveRuntimeClientV1.Transport proxy() {
      return (LiveRuntimeClientV1.Transport)
          Proxy.newProxyInstance(
              LiveRuntimeClientV1.class.getClassLoader(),
              new Class<?>[] {LiveRuntimeClientV1.Transport.class},
              this);
    }

    @Override
    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] arguments) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "ClosedCampaignResourcesMemoryTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == arguments[0]);
      }
      proxyCalls.incrementAndGet();
      if ("bootstrapHostRuntime".equals(name)) {
        return bootstrapResponse();
      }
      if ("close".equals(name)) {
        closeCalls++;
        return closedResponse();
      }
      if ("exportCommittedSnapshot".equals(name)) {
        exportCalls++;
        throw new AssertionError("closed client must not export");
      }
      throw new AssertionError("closed client reached unexpected transport method: " + name);
    }

    private static String bootstrapResponse() {
      return "{\"status\":\"BOOTSTRAPPED\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":41,\"sequence\":0,\"generation\":\""
          + GENERATION
          + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
          + INITIAL_HASH
          + "\",\"result\":{\"bootstrapVersion\":1,\"primaryInstrumentId\":\"equity:aaa\","
          + "\"marketCount\":1,\"accountCount\":1,\"configurationHash\":\""
          + repeat('b')
          + "\",\"compositionHash\":\""
          + repeat('c')
          + "\",\"bootstrapHash\":\""
          + repeat('d')
          + "\"},\"snapshotJson\":null}";
    }

    private static String closedResponse() {
      return "{\"status\":\"CLOSED\",\"diagnosticCode\":null,\"diagnostic\":null,"
          + "\"handleId\":41,\"sequence\":0,\"generation\":\""
          + GENERATION
          + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
          + INITIAL_HASH
          + "\",\"result\":null,\"snapshotJson\":null}";
    }
  }
}
