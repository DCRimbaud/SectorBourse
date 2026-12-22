/*
 * 测试职责：验证统一 Transport 包装器注入上下文、复用失败重试身份并隔离并发操作。
 * 边界：仅使用内存传输替身，不加载 DLL、不访问游戏或存档。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveOperationTransportV1Test {
  @Test
  void retriesSameStableWriteWithSameOperationAndNextAttempt() {
    LiveOperationTransportV1.Coordinator coordinator = new LiveOperationTransportV1.Coordinator();
    RecordingTransport delegate = new RecordingTransport();
    LiveRuntimeClientV1.Transport transport =
        LiveOperationTransportV1.wrap(delegate.proxy(), coordinator);
    String order = "{\"accountId\":\"acct-a\",\"idempotencyKey\":\"order-42\"}";

    LiveOperationTransportV1.DispatchV1 first =
        LiveOperationTransportV1.begin("submit", coordinator, null);
    transport.submit(7L, order);
    first = LiveOperationTransportV1.finish(first);
    first.failed(true);

    LiveOperationTransportV1.DispatchV1 resync =
        LiveOperationTransportV1.begin("readView", coordinator, null);
    transport.readView(7L, "{\"accountId\":\"acct-a\"}");
    resync = LiveOperationTransportV1.finish(resync);
    resync.failed(false);

    LiveOperationTransportV1.DispatchV1 retry =
        LiveOperationTransportV1.begin("submit", coordinator, null);
    transport.submit(7L, order);
    retry = LiveOperationTransportV1.finish(retry);
    retry.failed(false);

    Map<String, Object> firstContext = context(delegate.requests.get(0));
    Map<String, Object> retryContext = context(delegate.requests.get(2));
    assertEquals(firstContext.get("operationId"), retryContext.get("operationId"));
    assertEquals(1L, firstContext.get("attemptNumber"));
    assertEquals(2L, retryContext.get("attemptNumber"));
    assertNotEquals(firstContext.get("attemptId"), retryContext.get("attemptId"));
    assertEquals("UI_CLICK", firstContext.get("origin"));
    assertEquals(
        "order-42",
        ((Map<?, ?>) StrictJson.parseObject(delegate.requests.get(0))).get("idempotencyKey"));

    LiveOperationTransportV1.Coordinator independent = new LiveOperationTransportV1.Coordinator();
    RecordingTransport independentDelegate = new RecordingTransport();
    LiveRuntimeClientV1.Transport independentTransport =
        LiveOperationTransportV1.wrap(independentDelegate.proxy(), independent);
    LiveOperationTransportV1.DispatchV1 fresh =
        LiveOperationTransportV1.begin("submit", independent, null);
    independentTransport.submit(7L, order);
    fresh = LiveOperationTransportV1.finish(fresh);
    fresh.failed(false);
    assertEquals(
        firstContext.get("operationId"),
        context(independentDelegate.requests.get(0)).get("operationId"));

    LiveOperationTransportV1.DispatchV1 different =
        LiveOperationTransportV1.begin("submit", coordinator, null);
    transport.submit(7L, "{\"accountId\":\"acct-a\",\"idempotencyKey\":\"order-43\"}");
    different = LiveOperationTransportV1.finish(different);
    different.failed(false);
    assertNotEquals(
        firstContext.get("operationId"), context(delegate.requests.get(3)).get("operationId"));
  }

  @Test
  void wrapsNoBodyCallsAndEnforcesOneExplicitContext() {
    LiveOperationTransportV1.Coordinator coordinator = new LiveOperationTransportV1.Coordinator();
    RecordingTransport delegate = new RecordingTransport();
    LiveRuntimeClientV1.Transport transport =
        LiveOperationTransportV1.wrap(delegate.proxy(), coordinator);

    LiveOperationTransportV1.DispatchV1 snapshot =
        LiveOperationTransportV1.begin("snapshot", coordinator, null);
    transport.snapshot(7L);
    snapshot = LiveOperationTransportV1.finish(snapshot);
    snapshot.failed(false);
    assertEquals("snapshotWithRequest", delegate.operations.get(0));
    assertEquals("OBSERVER", context(delegate.requests.get(0)).get("origin"));

    LiveRuntimeOperationContextV1 explicit =
        LiveRuntimeOperationContextV1.derive(
            LiveRuntimeOperationContextV1.Origin.SAVE, "diag02/explicit/7");
    LiveOperationTransportV1.ExplicitScopeV1 scope =
        LiveOperationTransportV1.pushExplicit(explicit);
    try {
      LiveOperationTransportV1.DispatchV1 first =
          LiveOperationTransportV1.begin("readRisk", coordinator, null);
      transport.readRisk(7L, "{\"accountId\":\"acct-a\"}");
      first = LiveOperationTransportV1.finish(first);
      first.failed(false);
      Map<String, Object> injected = context(delegate.requests.get(1));
      assertEquals("SAVE", injected.get("origin"));
      assertEquals(explicit.operationId(), injected.get("operationId"));
      assertEquals(explicit.attemptId(), injected.get("attemptId"));
      assertThrows(
          IllegalStateException.class,
          () -> LiveOperationTransportV1.begin("readRisk", coordinator, null));
    } finally {
      LiveOperationTransportV1.popExplicit(scope);
    }

    LiveOperationTransportV1.DispatchV1 malformed =
        LiveOperationTransportV1.begin("preview", coordinator, null);
    try {
      assertThrows(IllegalArgumentException.class, () -> transport.preview(7L, "[1]"));
      assertThrows(
          IllegalArgumentException.class,
          () -> transport.preview(7L, "{\"operationContext\":null}"));
    } finally {
      LiveOperationTransportV1.finish(malformed);
    }
  }

  @Test
  void diagnosticSessionHandleTravelsWithRequestContextWithoutChangingPayloadOwner() {
    LiveOperationTransportV1.Coordinator coordinator =
        new LiveOperationTransportV1.Coordinator(41L);
    RecordingTransport delegate = new RecordingTransport();
    LiveRuntimeClientV1.Transport transport =
        LiveOperationTransportV1.wrap(delegate.proxy(), coordinator);
    LiveOperationTransportV1.DispatchV1 pending =
        LiveOperationTransportV1.begin("readRisk", coordinator, null);
    transport.readRisk(7L, "{\"accountId\":\"acct-a\"}");
    pending = LiveOperationTransportV1.finish(pending);
    pending.failed(false);

    Map<String, Object> request = StrictJson.parseObject(delegate.requests.get(0));
    assertEquals(41L, request.get("diagnosticSessionHandleId"));
    assertEquals("acct-a", request.get("accountId"));
    assertTrue(request.get("operationContext") instanceof Map);
  }

  @Test
  void concurrentDifferentOperationsNeverShareAttemptIdentity() throws Exception {
    LiveOperationTransportV1.Coordinator coordinator = new LiveOperationTransportV1.Coordinator();
    RecordingTransport delegate = new RecordingTransport();
    LiveRuntimeClientV1.Transport transport =
        LiveOperationTransportV1.wrap(delegate.proxy(), coordinator);
    ExecutorService workers = Executors.newFixedThreadPool(8);
    try {
      List<Future<Map<String, Object>>> futures = new ArrayList<Future<Map<String, Object>>>();
      for (int index = 0; index < 16; index++) {
        final int ordinal = index;
        futures.add(
            workers.submit(
                () -> {
                  LiveOperationTransportV1.DispatchV1 pending =
                      LiveOperationTransportV1.begin("submit", coordinator, null);
                  transport.submit(7L, "{\"idempotencyKey\":\"concurrent-order-" + ordinal + "\"}");
                  pending = LiveOperationTransportV1.finish(pending);
                  pending.failed(true);
                  return context(delegate.lastRequest.get());
                }));
      }
      Set<Object> operationIds = new HashSet<Object>();
      Set<Object> attemptIds = new HashSet<Object>();
      for (Future<Map<String, Object>> future : futures) {
        Map<String, Object> value = future.get();
        assertTrue(operationIds.add(value.get("operationId")));
        assertTrue(attemptIds.add(value.get("attemptId")));
        assertEquals(1L, value.get("attemptNumber"));
      }
    } finally {
      workers.shutdownNow();
    }
  }

  private static Map<String, Object> context(String requestJson) {
    Map<String, Object> request = StrictJson.parseObject(requestJson);
    @SuppressWarnings("unchecked")
    Map<String, Object> context = (Map<String, Object>) request.get("operationContext");
    return context;
  }

  private static final class RecordingTransport implements InvocationHandler {
    private final List<String> operations = Collections.synchronizedList(new ArrayList<String>());
    private final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
    private final ThreadLocal<String> lastRequest = new ThreadLocal<String>();

    private LiveRuntimeClientV1.Transport proxy() {
      return (LiveRuntimeClientV1.Transport)
          Proxy.newProxyInstance(
              LiveOperationTransportV1Test.class.getClassLoader(),
              new Class<?>[] {LiveRuntimeClientV1.Transport.class},
              this);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) {
      if (method.getDeclaringClass() == Object.class) {
        switch (method.getName()) {
          case "toString":
            return "RecordingTransport";
          case "hashCode":
            return Integer.valueOf(System.identityHashCode(proxy));
          case "equals":
            return Boolean.valueOf(proxy == arguments[0]);
          default:
            throw new UnsupportedOperationException(method.getName());
        }
      }
      operations.add(method.getName());
      String request = "";
      if (arguments != null
          && arguments.length > 0
          && arguments[arguments.length - 1] instanceof String) {
        request = (String) arguments[arguments.length - 1];
      }
      requests.add(request);
      lastRequest.set(request);
      return "{}";
    }
  }
}
