/*
 * 测试职责：验证 live 客户端在成功、可恢复失败重试、显式上下文和畸形响应下保持请求身份。
 * 边界：使用内存 Transport 替身，不加载 DLL、不启动游戏或访问存档。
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class LiveRuntimeOperationContextClientTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String DIAGNOSTIC = "SXB-LIVE-INSUFFICIENT-MARGIN";

  @Test
  void successResponseCarriesContextIntoObservationAndClearsStalePreflightContext()
      throws Exception {
    ContextTransport transport = new ContextTransport();
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initializeContextual("{}", transport.proxy());

    LiveRuntimeOperationContextV1 initialized =
        client.observation().operationContext().orElseThrow(AssertionError::new);
    assertEquals(LiveRuntimeOperationContextV1.Origin.LOAD, initialized.origin());
    assertTrue(initialized.incidentId().orElseThrow().startsWith("sxb-incident-v1-"));
    assertEquals(initialized.operationId(), context(transport.requests.get(0)).get("operationId"));

    client.close();
    assertEquals("closeWithRequest", transport.operations.get(1));
    assertTrue(transport.requests.get(1).contains("\"operationContext\""));

    LiveRuntimeClientException closed =
        assertThrows(LiveRuntimeClientException.class, client::snapshot);
    assertTrue(closed.operationContext().isEmpty());
  }

  @Test
  void recoverableFailureRetryReusesOperationAndIncrementsAttempt() {
    ContextTransport transport = new ContextTransport();
    transport.errorOnRisk = true;
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initializeContextual("{}", transport.proxy());

    LiveRuntimeClientException first =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> client.readRisk("acct-a", "stock-risk-retail-2x-v1", 0L));
    LiveRuntimeClientException second =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> client.readRisk("acct-a", "stock-risk-retail-2x-v1", 0L));

    assertEquals(DIAGNOSTIC, first.diagnosticCode());
    assertTrue(first.retryable());
    assertEquals(first.operationId(), second.operationId());
    assertEquals(1L, first.attemptNumber().orElseThrow(AssertionError::new));
    assertEquals(2L, second.attemptNumber().orElseThrow(AssertionError::new));
    assertNotEquals(first.attemptId(), second.attemptId());
    assertEquals(first.incidentId(), second.incidentId());
    assertEquals(
        first
            .operationContext()
            .orElseThrow(AssertionError::new)
            .forResult(DIAGNOSTIC)
            .incidentId(),
        first.incidentId());
    assertTrue(first.getMessage().contains("operationId=" + first.operationId()));
    assertTrue(first.getMessage().contains("attemptId=" + first.attemptId().orElseThrow()));

    Map<String, Object> firstRequest = context(transport.readRiskRequests.get(0));
    Map<String, Object> retryRequest = context(transport.readRiskRequests.get(1));
    assertEquals(firstRequest.get("operationId"), retryRequest.get("operationId"));
    assertEquals(1L, firstRequest.get("attemptNumber"));
    assertEquals(2L, retryRequest.get("attemptNumber"));
    assertNotEquals(firstRequest.get("attemptId"), retryRequest.get("attemptId"));
  }

  @Test
  void explicitContextAppliesForOneRequestAndSurvivesInExceptionAndLogs() throws Exception {
    ContextTransport transport = new ContextTransport();
    transport.errorOnRisk = true;
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initializeContextual("{}", transport.proxy());
    LiveRuntimeOperationContextV1 explicit =
        LiveRuntimeOperationContextV1.derive(
            LiveRuntimeOperationContextV1.Origin.UI_CLICK, "diag02/ui-order/7");

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                client.withOperationContext(
                    explicit, () -> client.readRisk("acct-a", "stock-risk-retail-2x-v1", 0L)));

    assertEquals(explicit.operationId(), failure.operationId());
    assertEquals(explicit.attemptId(), failure.attemptId().orElseThrow(AssertionError::new));
    Map<String, Object> sent = context(transport.readRiskRequests.get(0));
    assertEquals(explicit.operationId(), sent.get("operationId"));
    assertEquals(explicit.attemptId(), sent.get("attemptId"));

    LiveRuntimeOperationContextV1 logged = explicit.forResult("SXB-LIVE-SUCCESS");
    LiveOperationProtocolV1.setCurrent(logged);
    try {
      Method contextFields = RustTradingRuntimeSessionV1.class.getDeclaredMethod("contextFields");
      contextFields.setAccessible(true);
      String fields = (String) contextFields.invoke(null);
      assertTrue(fields.contains("operationId=" + explicit.operationId()));
      assertTrue(fields.contains("attemptId=" + explicit.attemptId()));
      assertTrue(fields.contains("incidentId=" + logged.incidentId().orElseThrow()));
    } finally {
      LiveOperationProtocolV1.clearCurrent();
    }
  }

  @Test
  void missingMismatchedOrMalformedResponseContextFailsClosed() {
    assertContextRejected("omitContext", false);
    assertContextRejected("differentOperation", false);
    assertContextRejected("tamperedAttempt", true);
    assertContextRejected("unknownContextField", true);
    assertContextRejected("duplicateContext", true);
    assertContextRejected("missingErrorDiagnostic", false);
  }

  @Test
  void nativeTransportFailureKeepsRequestContextAndClosesAsFatal() {
    ContextTransport transport = new ContextTransport();
    transport.throwOnRisk = true;
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initializeContextual("{}", transport.proxy());

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> client.readRisk("acct-a", "stock-risk-retail-2x-v1", 0L));

    assertEquals(LiveRuntimeClientV1.TRANSPORT_DIAGNOSTIC, failure.diagnosticCode());
    assertEquals("FATAL", failure.recoverability());
    assertTrue(failure.operationContext().isPresent());
    assertTrue(failure.attemptId().orElseThrow(AssertionError::new).startsWith("sxb-attempt-v1-"));
    assertTrue(
        failure.incidentId().orElseThrow(AssertionError::new).startsWith("sxb-incident-v1-"));
  }

  private static void assertContextRejected(String mode, boolean formatFailure) {
    ContextTransport transport = new ContextTransport();
    transport.errorOnRisk = true;
    transport.responseMode = mode;
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initializeContextual("{}", transport.proxy());
    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> client.readRisk("acct-a", "stock-risk-retail-2x-v1", 0L));
    if (formatFailure) {
      assertEquals(LiveRuntimeClientV1.FORMAT_DIAGNOSTIC, failure.diagnosticCode());
    } else {
      assertEquals(LiveRuntimeClientV1.ENVELOPE_DIAGNOSTIC, failure.diagnosticCode());
    }
    assertTrue(failure.getMessage().startsWith("SXB-JAVA-LIVE-"));
  }

  private static Map<String, Object> context(String requestJson) {
    Map<String, Object> request = StrictJson.parseObject(requestJson);
    @SuppressWarnings("unchecked")
    Map<String, Object> context = (Map<String, Object>) request.get("operationContext");
    return context;
  }

  private static final class ContextTransport implements InvocationHandler {
    private final List<String> operations = new ArrayList<String>();
    private final List<String> requests = new ArrayList<String>();
    private final List<String> readRiskRequests = new ArrayList<String>();
    private boolean errorOnRisk;
    private boolean throwOnRisk;
    private String responseMode = "normal";

    private LiveRuntimeClientV1.Transport proxy() {
      return (LiveRuntimeClientV1.Transport)
          Proxy.newProxyInstance(
              LiveRuntimeOperationContextClientTest.class.getClassLoader(),
              new Class<?>[] {LiveRuntimeClientV1.Transport.class},
              this);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) {
      if (method.getDeclaringClass() == Object.class) {
        switch (method.getName()) {
          case "toString":
            return "ContextTransport";
          case "hashCode":
            return Integer.valueOf(System.identityHashCode(proxy));
          case "equals":
            return Boolean.valueOf(proxy == arguments[0]);
          default:
            throw new UnsupportedOperationException(method.getName());
        }
      }
      String operation = method.getName();
      operations.add(operation);
      if ("initialize".equals(operation)) {
        String request = (String) arguments[0];
        requests.add(request);
        return envelope("INITIALIZED", 7L, request, true, null);
      }
      if ("closeWithRequest".equals(operation)) {
        String request = (String) arguments[1];
        requests.add(request);
        return envelope("CLOSED", 7L, request, true, null);
      }
      if ("readRisk".equals(operation)) {
        String request = (String) arguments[1];
        requests.add(request);
        readRiskRequests.add(request);
        if (throwOnRisk) {
          throw new IllegalStateException("native transport unavailable");
        }
        if (errorOnRisk) {
          return errorEnvelope(request);
        }
        throw new AssertionError("readRisk success response is not configured");
      }
      throw new UnsupportedOperationException(operation);
    }

    private String errorEnvelope(String request) {
      LiveRuntimeOperationContextV1 responseContext = requestContext(request).forResult(DIAGNOSTIC);
      String responseContextJson = responseContextJson(responseContext);
      if ("omitContext".equals(responseMode)) {
        responseContextJson = null;
      } else if ("differentOperation".equals(responseMode)) {
        LiveRuntimeOperationContextV1 other =
            LiveRuntimeOperationContextV1.derive(
                    LiveRuntimeOperationContextV1.Origin.OBSERVER, "other-operation")
                .forResult(DIAGNOSTIC);
        responseContextJson = responseContextJson(other);
      } else if ("tamperedAttempt".equals(responseMode)) {
        responseContextJson =
            responseContextJson.replace(
                responseContext.attemptId(),
                "sxb-attempt-v1-0000000000000000000000000000000000000000000000000000000000000000");
      } else if ("unknownContextField".equals(responseMode)) {
        responseContextJson =
            responseContextJson.replace("\"incidentId\":", "\"extra\":1,\"incidentId\":");
      }
      StringBuilder output = new StringBuilder();
      output.append("{\"status\":\"ERROR\",\"diagnosticCode\":");
      output.append(
          "missingErrorDiagnostic".equals(responseMode) ? "null" : "\"" + DIAGNOSTIC + "\"");
      output.append(",\"diagnostic\":\"insufficient margin\",\"handleId\":null,");
      output.append("\"sequence\":null,\"generation\":null,\"dayId\":null,\"tick\":null,");
      output.append(
          "\"ledgerTick\":null,\"stateHash\":null,\"result\":null,\"snapshotJson\":null,");
      output.append("\"severity\":\"ERROR\",\"recoverability\":\"RECOVERABLE\",");
      output.append("\"retryable\":true,\"playerMessageKey\":\"sxb.error.ui.read_failed\",");
      output.append("\"operationId\":\"").append(responseContext.operationId()).append("\",");
      output.append("\"domainReasonCode\":\"INSUFFICIENT_MARGIN\"");
      if (responseContextJson != null) {
        output.append(",\"operationContext\":").append(responseContextJson);
        if ("duplicateContext".equals(responseMode)) {
          output.append(",\"operationContext\":").append(responseContextJson);
        }
      }
      return output.append('}').toString();
    }

    private static String envelope(
        String status, long handleId, String request, boolean success, String diagnosticCode) {
      LiveRuntimeOperationContextV1 responseContext =
          requestContext(request).forResult(success ? "SXB-LIVE-SUCCESS" : diagnosticCode);
      return "{"
          + "\"status\":\""
          + status
          + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
          + handleId
          + ",\"sequence\":0,\"generation\":\"0000000001\",\"dayId\":1,\"tick\":0,"
          + "\"ledgerTick\":0,\"stateHash\":\""
          + HASH
          + "\",\"result\":null,\"snapshotJson\":null,\"operationContext\":"
          + responseContextJson(responseContext)
          + "}";
    }

    private static LiveRuntimeOperationContextV1 requestContext(String requestJson) {
      Map<String, Object> raw = context(requestJson);
      LiveRuntimeOperationContextV1.Origin origin =
          LiveRuntimeOperationContextV1.Origin.valueOf((String) raw.get("origin"));
      long attemptNumber = ((Number) raw.get("attemptNumber")).longValue();
      LiveRuntimeOperationContextV1 context =
          LiveRuntimeOperationContextV1.forAttempt(
              origin, (String) raw.get("operationId"), attemptNumber);
      assertEquals(context.attemptId(), raw.get("attemptId"));
      return context;
    }

    private static String responseContextJson(LiveRuntimeOperationContextV1 context) {
      return "{\"schemaVersion\":1,\"origin\":\""
          + context.origin().name()
          + "\",\"operationId\":\""
          + context.operationId()
          + "\",\"attemptNumber\":"
          + context.attemptNumber()
          + ",\"attemptId\":\""
          + context.attemptId()
          + "\",\"incidentId\":\""
          + context.incidentId().orElseThrow(AssertionError::new)
          + "\"}";
    }
  }
}
